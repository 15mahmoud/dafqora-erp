package com.businessos.onboarding;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import com.businessos.inventory.InventoryLedgerEngine;
import com.businessos.inventory.StockMovementType;
import com.businessos.onboarding.OpeningDtos.*;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

import static com.businessos.identity.TenantRole.ROLE_OWNER;

@Service
public class OpeningService {
    private static final String STOCK_REFERENCE = "OPENING_BALANCE";
    private static final BigDecimal LIMIT = new BigDecimal("999999999999999.9999");
    private static final BigDecimal ZERO = new BigDecimal("0.0000");

    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;
    private final NamedParameterJdbcTemplate named;
    private final InventoryLedgerEngine inventory;
    private final BranchAuthorizationService branches;
    private final SessionContext sessions;
    private final IdempotencyService idempotency;

    public OpeningService(JdbcTemplate jdbc, EntityManager entityManager, InventoryLedgerEngine inventory,
                          BranchAuthorizationService branches, SessionContext sessions,
                          IdempotencyService idempotency) {
        this.jdbc = jdbc;
        this.entityManager = entityManager;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.inventory = inventory;
        this.branches = branches;
        this.sessions = sessions;
        this.idempotency = idempotency;
    }

    @Transactional(readOnly = true)
    public Details get(UUID branchId) {
        AuthenticatedUser actor = owner(branchId, false);
        UUID tenant = actor.tenantId();
        var batches = jdbc.query("""
                SELECT id, inventory_count, receivables_count, payables_count, inventory_value,
                       receivables_total, payables_total
                FROM opening_balance_batches WHERE tenant_id=? AND branch_id=?
                """, (rs, row) -> new Summary(rs.getObject("id", UUID.class), branchId,
                rs.getInt("inventory_count"), rs.getInt("receivables_count"), rs.getInt("payables_count"),
                rs.getBigDecimal("inventory_value"), rs.getBigDecimal("receivables_total"),
                rs.getBigDecimal("payables_total")), tenant, branchId);
        if (batches.isEmpty()) return new Details(null, List.of(), List.of());
        return new Details(batches.getFirst(), debts(tenant, branchId, DebtKind.RECEIVABLE),
                debts(tenant, branchId, DebtKind.PAYABLE));
    }

    @Transactional(readOnly = true)
    public Summary preview(Request request) {
        var actor = owner(request.branchId(), true);
        rejectApplied(actor.tenantId(), request.branchId());
        return validate(actor.tenantId(), request, null);
    }

    @Transactional
    public Summary apply(String key, Request request) {
        var actor = owner(request.branchId(), true);
        if (key == null || key.isBlank()) {
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "مفتاح الطلب مطلوب");
        }
        return idempotency.execute(actor.tenantId(), "opening-balance:" + request.branchId(), key,
                List.of(actor.userId(), request), () -> post(actor, request), Summary.class);
    }

    private Summary post(AuthenticatedUser actor, Request request) {
        UUID tenant = actor.tenantId();
        UUID branch = request.branchId();
        rejectApplied(tenant, branch);
        var summary = validate(tenant, request, UUID.randomUUID());
        int inserted = jdbc.update("""
                INSERT INTO opening_balance_batches (id,tenant_id,branch_id,inventory_count,receivables_count,
                  payables_count,inventory_value,receivables_total,payables_total,created_by)
                VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT (tenant_id,branch_id) DO NOTHING
                """, summary.batchId(), tenant, branch, summary.inventoryCount(), summary.receivablesCount(),
                summary.payablesCount(), summary.inventoryValue(), summary.receivablesTotal(),
                summary.payablesTotal(), actor.userId());
        if (inserted != 1) throw alreadyApplied();

        // Serialize legacy exposure changes with wholesale order authorization.
        request.receivables().stream().map(DebtRow::partyId).distinct().sorted().forEach(customer ->
                jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))", Object.class,
                        "wholesale-credit:" + tenant + ":" + branch + ":" + customer));

        int stockProcessed = 0;
        for (var item : request.inventory().stream().sorted(Comparator.comparing(StockRow::productId)).toList()) {
            // Normal sales/receipts also lock this row, so conflicting stock changes are serialized.
            var balance = inventory.lockOrCreateBalance(tenant, branch, item.productId());
            if (balance.getQuantityOnHand().signum() != 0) throw existingStock();
            rejectStockHistory(tenant, branch, item.productId());
            inventory.recordIncoming(tenant, branch, item.productId(), StockMovementType.ADJUSTMENT_IN,
                    item.quantity(), item.unitCost(), actor.userId(), STOCK_REFERENCE, summary.batchId(), null);
            // The engine has already flushed all writes; cap per-flush dirty checks on large uploads.
            // This does not commit or release row locks.
            if (++stockProcessed % 64 == 0) entityManager.clear();
        }

        // Mirror opening payables into the established supplier balance projection, without inventing
        // a purchase invoice or cash movement. Aggregate by supplier and lock in a fixed order.
        for (var entry : supplierTotals(request.payables()).entrySet()) {
            int updated = jdbc.update("""
                    UPDATE suppliers SET current_balance=current_balance+?, updated_at=NOW()
                    WHERE tenant_id=? AND id=? AND is_active AND current_balance+? <= ?
                    """, entry.getValue(), tenant, entry.getKey(), entry.getValue(), LIMIT);
            if (updated != 1) throw BusinessException.conflict("OPENING_SUPPLIER_CHANGED",
                    "رصيد المورد أو حالته تغيّرت. راجع بيانات الاستيراد ثم حاول مرة أخرى");
        }
        insertDebts(tenant, branch, summary.batchId(), request.receivables(), DebtKind.RECEIVABLE);
        insertDebts(tenant, branch, summary.batchId(), request.payables(), DebtKind.PAYABLE);
        return summary;
    }

    private Summary validate(UUID tenant, Request req, UUID batchId) {
        if (req.inventory().isEmpty() && req.receivables().isEmpty() && req.payables().isEmpty()) {
            throw BusinessException.badRequest("OPENING_ROWS_REQUIRED", "أضف سطراً واحداً على الأقل");
        }
        var seenProducts = new HashSet<UUID>();
        BigDecimal inventoryValue = ZERO;
        var products = stockInputs(tenant, req.branchId(), req.inventory());
        for (var row : req.inventory()) {
            if (!seenProducts.add(row.productId())) throw BusinessException.badRequest(
                    "OPENING_DUPLICATE_PRODUCT", "يجب إدخال الصنف مرة واحدة لكل فرع");
            var actual = products.get(row.productId());
            if (actual == null) throw BusinessException.notFound("PRODUCT_NOT_FOUND", "المنتج غير موجود أو غير نشط");
            if (actual.used()) throw existingStock();
            if (!actual.decimal() && row.quantity().stripTrailingZeros().scale() > 0) {
                throw BusinessException.badRequest("DECIMAL_QUANTITY_NOT_ALLOWED", "الصنف لا يقبل الكميات العشرية");
            }
            var value = row.quantity().multiply(row.unitCost()).setScale(4, RoundingMode.HALF_UP);
            inventoryValue = checked(inventoryValue.add(value));
        }
        BigDecimal receivables = validateDebts(tenant, req.receivables(), DebtKind.RECEIVABLE);
        BigDecimal payables = validateDebts(tenant, req.payables(), DebtKind.PAYABLE);
        var totals = supplierTotals(req.payables());
        if (!totals.isEmpty()) named.query(
                "SELECT id,current_balance FROM suppliers WHERE tenant_id=:tenant AND id IN (:ids)",
                Map.of("tenant", tenant, "ids", totals.keySet()), rs -> {
                    var id = rs.getObject("id", UUID.class);
                    checked(rs.getBigDecimal("current_balance").add(totals.get(id)));
                });
        return new Summary(batchId, req.branchId(), req.inventory().size(), req.receivables().size(),
                req.payables().size(), inventoryValue, receivables, payables);
    }

    private Map<UUID, StockInput> stockInputs(UUID tenant, UUID branch, List<StockRow> rows) {
        var result = new HashMap<UUID, StockInput>();
        if (rows.isEmpty()) return result;
        var ids = rows.stream().map(StockRow::productId).distinct().toList();
        named.query("""
                SELECT p.id,p.allow_decimal_qty,(COALESCE(b.quantity_on_hand,0)<>0 OR EXISTS(
                       SELECT 1 FROM stock_movements m WHERE m.tenant_id=:tenant AND m.branch_id=:branch AND m.product_id=p.id)) AS used
                FROM products p LEFT JOIN stock_balances b ON b.tenant_id=p.tenant_id AND b.product_id=p.id AND b.branch_id=:branch
                WHERE p.tenant_id=:tenant AND p.is_active AND p.id IN (:ids)
                """, Map.of("tenant", tenant, "branch", branch, "ids", ids), rs -> {
            result.put(rs.getObject("id", UUID.class), new StockInput(rs.getBoolean("allow_decimal_qty"), rs.getBoolean("used")));
        });
        return result;
    }

    private BigDecimal validateDebts(UUID tenant, List<DebtRow> rows, DebtKind kind) {
        if (rows.isEmpty()) return ZERO;
        var ids = rows.stream().map(DebtRow::partyId).distinct().toList();
        var parties = new HashSet<>(named.queryForList(
                "SELECT id FROM " + kind.partyTable + " WHERE tenant_id=:tenant AND id IN (:ids) AND is_active",
                Map.of("tenant", tenant, "ids", ids), UUID.class));
        var seen = new HashSet<DebtKey>();
        BigDecimal total = ZERO;
        for (var row : rows) {
            if (!seen.add(new DebtKey(row.partyId(), row.reference().strip()))) {
                throw BusinessException.badRequest("OPENING_DUPLICATE_REFERENCE", "مرجع مكرر لنفس العميل أو المورد");
            }
            if (row.dueDate() != null && (row.dueDate().getYear() < 1900 || row.dueDate().getYear() > 9999)) {
                throw BusinessException.badRequest("OPENING_INVALID_DUE_DATE", "تاريخ الاستحقاق خارج النطاق المسموح");
            }
            if (!parties.contains(row.partyId())) throw BusinessException.notFound(
                    "OPENING_PARTY_NOT_FOUND", "العميل أو المورد غير موجود أو غير نشط");
            total = checked(total.add(row.amount()));
        }
        return total;
    }

    private static TreeMap<UUID, BigDecimal> supplierTotals(List<DebtRow> payables) {
        var totals = new TreeMap<UUID, BigDecimal>();
        for (var row : payables) totals.merge(row.partyId(), row.amount(), BigDecimal::add);
        return totals;
    }

    private void insertDebts(UUID tenant, UUID branch, UUID batch, List<DebtRow> rows, DebtKind kind) {
        if (rows.isEmpty()) return;
        jdbc.batchUpdate("""
                INSERT INTO %s (id,tenant_id,branch_id,batch_id,%s,amount,reference,due_date)
                VALUES (?,?,?,?,?,?,?,?)
                """.formatted(kind.table, kind.partyColumn), rows, 256, (ps, row) -> {
            ps.setObject(1, UUID.randomUUID());
            ps.setObject(2, tenant);
            ps.setObject(3, branch);
            ps.setObject(4, batch);
            ps.setObject(5, row.partyId());
            ps.setBigDecimal(6, row.amount());
            ps.setString(7, row.reference().strip());
            ps.setObject(8, row.dueDate(), java.sql.Types.DATE);
        });
    }

    private List<Debt> debts(UUID tenant, UUID branch, DebtKind kind) {
        return jdbc.query("""
                SELECT id, %s AS party_id, reference, due_date, amount, paid_amount, amount-paid_amount AS outstanding
                FROM %s WHERE tenant_id=? AND branch_id=? ORDER BY due_date NULLS LAST, reference,id
                """.formatted(kind.partyColumn, kind.table), (rs, n) -> new Debt(
                rs.getObject("id", UUID.class), rs.getObject("party_id", UUID.class), rs.getString("reference"),
                rs.getObject("due_date", LocalDate.class), rs.getBigDecimal("amount"), rs.getBigDecimal("paid_amount"),
                rs.getBigDecimal("outstanding")), tenant, branch);
    }

    private AuthenticatedUser owner(UUID branch, boolean mustBeActive) {
        var actor = sessions.requireRoles(ROLE_OWNER);
        branches.requireBranchAccess(actor, branch, mustBeActive);
        return actor;
    }

    private void rejectApplied(UUID tenant, UUID branch) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM opening_balance_batches WHERE tenant_id=? AND branch_id=?)
                """, Boolean.class, tenant, branch))) throw alreadyApplied();
    }

    private void rejectStockHistory(UUID tenant, UUID branch, UUID product) {
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM stock_movements WHERE tenant_id=? AND branch_id=? AND product_id=?)
                """, Boolean.class, tenant, branch, product))) throw existingStock();
    }

    private static BusinessException alreadyApplied() {
        return BusinessException.conflict("OPENING_ALREADY_APPLIED", "تم ترحيل الأرصدة الافتتاحية لهذا الفرع مسبقاً");
    }

    private static BusinessException existingStock() {
        return BusinessException.conflict("OPENING_STOCK_ALREADY_USED",
                "يوجد رصيد أو حركة مخزون سابقة لصنف مدرج في الرصيد الافتتاحي");
    }

    private static BigDecimal checked(BigDecimal total) {
        if (total.compareTo(LIMIT) > 0) throw BusinessException.badRequest(
                "OPENING_AMOUNT_TOO_LARGE", "إجمالي الرصيد يتجاوز الحد المسموح");
        return total;
    }

    private enum DebtKind {
        RECEIVABLE("opening_receivables", "wholesale_customers", "customer_id"),
        PAYABLE("opening_payables", "suppliers", "supplier_id");

        final String table, partyTable, partyColumn;
        DebtKind(String table, String partyTable, String partyColumn) {
            this.table = table;
            this.partyTable = partyTable;
            this.partyColumn = partyColumn;
        }
    }

    private record StockInput(boolean decimal, boolean used) {}

    private record DebtKey(UUID partyId, String reference) {}
}
