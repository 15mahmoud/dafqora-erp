package com.businessos.purchasing;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import com.businessos.identity.TenantRole;
import com.businessos.inventory.InventoryLedgerEngine;
import com.businessos.inventory.StockMovementType;
import com.businessos.purchasing.PurchaseDtos.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

import static com.businessos.identity.TenantRole.*;

@Service
public class PurchaseService {
    private static final BigDecimal ZERO = new BigDecimal("0.0000");
    private static final BigDecimal LIMIT = new BigDecimal("999999999999999.9999");
    private static final String SUPPLIER_COLS =
            "id, name_ar, name_en, phone, email, tax_no, address, current_balance, is_active";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final InventoryLedgerEngine inventory;
    private final BranchAuthorizationService branches;
    private final SessionContext sessions;
    private final IdempotencyService idempotency;

    public PurchaseService(JdbcTemplate jdbc, InventoryLedgerEngine inventory,
                           BranchAuthorizationService branches, SessionContext sessions,
                           IdempotencyService idempotency) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.inventory = inventory;
        this.branches = branches;
        this.sessions = sessions;
        this.idempotency = idempotency;
    }

    @Transactional(readOnly = true)
    public List<Supplier> listSuppliers(int page, int size) {
        var actor = sessions.requireRoles(ROLE_OWNER, ROLE_BRANCH_MANAGER);
        // Supplier identity is tenant-level reference data; only the owner sees the cross-branch balance.
        return jdbc.query("SELECT " + SUPPLIER_COLS + " FROM suppliers WHERE tenant_id = ? AND is_active "
                        + "ORDER BY name_ar, id LIMIT ? OFFSET ?", supplierMapper(actor.role()),
                actor.tenantId(), limit(size), offset(page, size));
    }

    @Transactional
    public Supplier createSupplier(CreateSupplier request) {
        var actor = sessions.requireRoles(ROLE_OWNER);
        var id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO suppliers (id,tenant_id,name_ar,name_en,phone,email,tax_no,address)
                VALUES (?,?,?,?,?,?,?,?)
                """, id, actor.tenantId(), required(request.nameAr()), clean(request.nameEn()), clean(request.phone()),
                clean(request.email()), clean(request.taxNo()), clean(request.address()));
        return jdbc.queryForObject("SELECT " + SUPPLIER_COLS + " FROM suppliers WHERE tenant_id=? AND id=?",
                supplierMapper(actor.role()), actor.tenantId(), id);
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrder> listOrders(UUID branchId, int page, int size) {
        var actor = purchasingView();
        branches.requireBranchAccess(actor, branchId, false);
        var heads = jdbc.query(HEAD + " WHERE po.tenant_id=? AND po.branch_id=? "
                        + "ORDER BY po.created_at DESC, po.id LIMIT ? OFFSET ?",
                HEAD_MAPPER, actor.tenantId(), branchId, limit(size), offset(page, size));
        return materialize(actor.tenantId(), heads);
    }

    @Transactional(readOnly = true)
    public PurchaseOrder getOrder(UUID id, UUID branchId) {
        var actor = purchasingView();
        branches.requireBranchAccess(actor, branchId, false);
        return snapshot(actor.tenantId(), branchId, id);
    }

    @Transactional
    public PurchaseOrder createOrder(CreateOrder request) {
        var actor = sessions.requireRoles(ROLE_OWNER, ROLE_BRANCH_MANAGER);
        UUID tenantId = actor.tenantId();
        branches.requireActiveBranchAccess(actor, request.branchId());
        requireActiveSupplier(tenantId, request.supplierId());

        BigDecimal total = ZERO;
        var products = new HashSet<UUID>();
        for (var line : request.lines()) {
            if (!products.add(line.productId())) {
                throw BusinessException.badRequest("DUPLICATE_PRODUCT", "يجب إدخال الصنف مرة واحدة لكل أمر شراء");
            }
            inventory.requireActiveProductAndValidateQty(tenantId, line.productId(), line.quantity());
            var taxable = amounts(line.quantity(), line.unitCost(), taxRate(line.taxRate()));
            total = checked(total.add(taxable.total()));
        }
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO purchase_orders(id, tenant_id, branch_id, supplier_id, order_number,
                                            ordered_total, notes, created_by)
                VALUES (?,?,?,?,?,?,?,?)
                """, id, tenantId, request.branchId(), request.supplierId(), required(request.orderNumber()),
                total, clean(request.notes()), actor.userId());
        for (var line : request.lines()) {
            jdbc.update("""
                    INSERT INTO purchase_order_lines(id, tenant_id, order_id, product_id, quantity, unit_cost, tax_rate)
                    VALUES (?,?,?,?,?,?,?)
                    """, UUID.randomUUID(), tenantId, id, line.productId(), line.quantity(), line.unitCost(),
                    taxRate(line.taxRate()));
        }
        return snapshot(tenantId, request.branchId(), id);
    }

    @Transactional
    public PurchaseOrder receive(UUID id, String requestKey, PostReceipt request) {
        var actor = purchasingView();
        UUID tenantId = actor.tenantId();
        branches.requireActiveBranchAccess(actor, request.branchId());
        if (requestKey == null || requestKey.isBlank()) {
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "مفتاح منع التكرار مطلوب للاستلام");
        }
        // The order ID in scope prevents cross-document replay. The actor in the
        // fingerprint prevents reusing another operator's cached response.
        return idempotency.execute(tenantId, "PO_RECEIPT:" + id, requestKey,
                new ReceiptFingerprint(actor.userId(), request),
                () -> applyReceipt(actor, id, request), PurchaseOrder.class);
    }

    private PurchaseOrder applyReceipt(AuthenticatedUser actor, UUID orderId, PostReceipt request) {
        UUID tenantId = actor.tenantId();
        UUID branchId = request.branchId();
        // All receipts of the same order serialize. Other orders lock inventory
        // products in a consistent order below.
        var locked = jdbc.query("""
                SELECT status, supplier_id FROM purchase_orders
                WHERE tenant_id=? AND branch_id=? AND id=? FOR UPDATE
                """, (rs, n) -> new LockedOrder(rs.getString(1), rs.getObject(2, UUID.class)),
                tenantId, branchId, orderId);
        var order = locked.stream().findFirst().orElseThrow(PurchaseService::missingOrder);
        if ("RECEIVED".equals(order.status())) {
            throw BusinessException.conflict("ORDER_ALREADY_RECEIVED", "تم استلام أمر الشراء بالكامل");
        }
        requireActiveSupplier(tenantId, order.supplierId());
        var lines = materialize(tenantId, List.of(head(tenantId, branchId, orderId))).getFirst().lines();
        Map<UUID, OrderLine> byId = new HashMap<>();
        lines.forEach(line -> byId.put(line.id(), line));

        BigDecimal subtotal = ZERO;
        BigDecimal taxTotal = ZERO;
        var touched = new ArrayList<ReceiptChange>();
        var distinct = new HashSet<UUID>();
        for (var item : request.lines()) {
            if (!distinct.add(item.lineId())) {
                throw BusinessException.badRequest("DUPLICATE_RECEIPT_LINE", "يجب إدخال كل بند مرة واحدة");
            }
            var line = byId.get(item.lineId());
            if (line == null) {
                throw BusinessException.notFound("ORDER_LINE_NOT_FOUND", "بند أمر الشراء غير موجود");
            }
            inventory.requireActiveProductAndValidateQty(tenantId, line.productId(), item.quantity());
            BigDecimal cumul = line.receivedQuantity().add(item.quantity());
            if (cumul.compareTo(line.quantity()) > 0) {
                throw BusinessException.conflict("RECEIPT_EXCEEDS_ORDER", "الكمية أكبر من المتبقي في أمر الشراء");
            }
            // Use cumulative rounded totals so split receipts always sum to the
            // line amount even for fractional quantities and tax.
            var previous = amounts(line.receivedQuantity(), line.unitCost(), line.taxRate());
            var after = amounts(cumul, line.unitCost(), line.taxRate());
            BigDecimal tax = after.tax().subtract(previous.tax());
            BigDecimal net = after.subtotal().subtract(previous.subtotal());
            subtotal = checked(subtotal.add(net));
            taxTotal = checked(taxTotal.add(tax));
            touched.add(new ReceiptChange(line, item.quantity(), cumul, tax, net.add(tax)));
        }
        BigDecimal total = checked(subtotal.add(taxTotal));
        UUID invoiceId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO purchase_invoices(id, tenant_id, branch_id, supplier_id, invoice_number, purchase_order_id,
                                              subtotal, tax_total, total_amount, notes, created_by)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, invoiceId, tenantId, branchId, order.supplierId(), required(request.invoiceNumber()), orderId,
                subtotal, taxTotal, total, clean(request.notes()), actor.userId());

        touched.sort(Comparator.comparing(c -> c.line().productId()));
        for (var change : touched) {
            var line = change.line();
            inventory.recordIncoming(tenantId, branchId, line.productId(), StockMovementType.RECEIPT,
                    change.quantity(), line.unitCost(), actor.userId(), "PURCHASE_RECEIPT", invoiceId,
                    clean(request.notes()));
            jdbc.update("""
                    INSERT INTO purchase_invoice_items(id,tenant_id,purchase_invoice_id,product_id,quantity,
                                                       unit_cost,tax_rate,line_tax,line_total)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """, UUID.randomUUID(), tenantId, invoiceId, line.productId(), change.quantity(),
                    line.unitCost(), line.taxRate(), change.tax(), change.total());
            jdbc.update("""
                    UPDATE purchase_order_lines SET received_quantity=?
                    WHERE tenant_id=? AND order_id=? AND id=?
                    """, change.receivedQuantity(), tenantId, orderId, line.id());
        }
        if (jdbc.update("""
                UPDATE suppliers SET current_balance=current_balance+?, updated_at=now()
                WHERE tenant_id=? AND id=? AND is_active
                """, total, tenantId, order.supplierId()) != 1) {
            throw BusinessException.conflict("SUPPLIER_INACTIVE", "المورد غير نشط حالياً");
        }
        boolean incomplete = Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM purchase_order_lines
                               WHERE tenant_id=? AND order_id=? AND received_quantity < quantity)
                """, Boolean.class, tenantId, orderId));
        jdbc.update("""
                UPDATE purchase_orders SET status=?
                WHERE tenant_id=? AND branch_id=? AND id=?
                """, incomplete ? "PARTIAL" : "RECEIVED", tenantId, branchId, orderId);
        return snapshot(tenantId, branchId, orderId);
    }

    private static final String HEAD = """
            SELECT po.id, po.branch_id, po.supplier_id, s.name_ar AS supplier_name,
                   po.order_number, po.status, po.ordered_total, po.notes, po.created_at
            FROM purchase_orders po JOIN suppliers s ON s.tenant_id=po.tenant_id AND s.id=po.supplier_id
            """;

    private static final RowMapper<Head> HEAD_MAPPER = (r, n) -> new Head(
            r.getObject("id", UUID.class), r.getObject("branch_id", UUID.class),
            r.getObject("supplier_id", UUID.class), r.getString("supplier_name"), r.getString("order_number"),
            r.getString("status"), r.getBigDecimal("ordered_total"), r.getString("notes"), instant(r, "created_at"));

    private Head head(UUID tenantId, UUID branchId, UUID id) {
        return jdbc.query(HEAD + " WHERE po.tenant_id=? AND po.branch_id=? AND po.id=?",
                HEAD_MAPPER, tenantId, branchId, id).stream().findFirst().orElseThrow(PurchaseService::missingOrder);
    }

    private PurchaseOrder snapshot(UUID tenantId, UUID branchId, UUID id) {
        return materialize(tenantId, List.of(head(tenantId, branchId, id))).getFirst();
    }

    private List<PurchaseOrder> materialize(UUID tenantId, List<Head> heads) {
        if (heads.isEmpty()) {
            return List.of();
        }
        var args = Map.of("tenantId", tenantId, "ids", heads.stream().map(Head::id).toList());
        Map<UUID, List<OrderLine>> lines = new HashMap<>();
        named.query("""
                SELECT ln.id, ln.order_id, ln.product_id, p.name_ar AS product_name,
                       ln.quantity, ln.received_quantity, ln.unit_cost, ln.tax_rate
                FROM purchase_order_lines ln JOIN products p ON p.tenant_id=ln.tenant_id AND p.id=ln.product_id
                WHERE ln.tenant_id=:tenantId AND ln.order_id IN (:ids)
                ORDER BY p.name_ar, ln.id
                """, args, r -> {
            var line = new OrderLine(r.getObject("id", UUID.class), r.getObject("product_id", UUID.class),
                    r.getString("product_name"), r.getBigDecimal("quantity"), r.getBigDecimal("received_quantity"),
                    r.getBigDecimal("unit_cost"), r.getBigDecimal("tax_rate"));
            lines.computeIfAbsent(r.getObject("order_id", UUID.class), k -> new ArrayList<>()).add(line);
        });
        Map<UUID, List<ReceiptSummary>> receipts = new HashMap<>();
        named.query("""
                SELECT id, purchase_order_id, invoice_number, total_amount, created_at
                FROM purchase_invoices
                WHERE tenant_id=:tenantId AND purchase_order_id IN (:ids) AND status='POSTED'
                ORDER BY created_at, id
                """, args, r -> {
            var summary = new ReceiptSummary(r.getObject("id", UUID.class), r.getString("invoice_number"),
                    r.getBigDecimal("total_amount"), instant(r, "created_at"));
            receipts.computeIfAbsent(r.getObject("purchase_order_id", UUID.class), k -> new ArrayList<>()).add(summary);
        });
        return heads.stream().map(h -> {
            var receiptsForOrder = receipts.getOrDefault(h.id(), List.of());
            var totalReceived = receiptsForOrder.stream().map(ReceiptSummary::totalAmount)
                    .reduce(ZERO, BigDecimal::add);
            return new PurchaseOrder(h.id(), h.branchId(), h.supplierId(), h.supplierName(), h.orderNumber(),
                    h.status(), h.orderedTotal(), totalReceived, h.notes(), h.createdAt(),
                    List.copyOf(lines.getOrDefault(h.id(), List.of())), List.copyOf(receiptsForOrder));
        }).toList();
    }

    private AuthenticatedUser purchasingView() {
        return sessions.requireRoles(ROLE_OWNER, ROLE_BRANCH_MANAGER, ROLE_INVENTORY_CLERK);
    }

    private void requireActiveSupplier(UUID tenantId, UUID supplierId) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM suppliers WHERE tenant_id=? AND id=? AND is_active)
                """, Boolean.class, tenantId, supplierId))) {
            throw BusinessException.notFound("SUPPLIER_NOT_FOUND", "المورد غير موجود أو غير نشط");
        }
    }

    private static BusinessException missingOrder() {
        return BusinessException.notFound("PURCHASE_ORDER_NOT_FOUND", "أمر الشراء غير موجود في هذا الفرع");
    }

    private static RowMapper<Supplier> supplierMapper(TenantRole role) {
        return (r, n) -> new Supplier(r.getObject("id", UUID.class), r.getString("name_ar"), r.getString("name_en"),
                r.getString("phone"), r.getString("email"), r.getString("tax_no"), r.getString("address"),
                role == ROLE_OWNER ? r.getBigDecimal("current_balance") : null, r.getBoolean("is_active"));
    }

    static Amounts amounts(BigDecimal qty, BigDecimal cost, BigDecimal taxRate) {
        BigDecimal subtotal = checked(qty.multiply(cost).setScale(4, RoundingMode.HALF_UP));
        BigDecimal tax = checked(subtotal.multiply(taxRate).movePointLeft(2).setScale(4, RoundingMode.HALF_UP));
        return new Amounts(subtotal, tax, checked(subtotal.add(tax)));
    }

    private static BigDecimal checked(BigDecimal b) {
        if (b.compareTo(LIMIT) > 0) {
            throw BusinessException.badRequest("PURCHASE_AMOUNT_TOO_LARGE", "قيمة الشراء تتجاوز الحد المسموح");
        }
        return b;
    }

    private static BigDecimal taxRate(BigDecimal taxRate) {
        return taxRate == null ? BigDecimal.ZERO : taxRate;
    }

    private static String required(String s) {
        String cleaned = clean(s);
        if (cleaned == null) throw BusinessException.badRequest("REQUIRED_TEXT", "القيمة النصية مطلوبة");
        return cleaned;
    }

    private static String clean(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static int limit(int requested) {
        return Math.max(1, Math.min(100, requested));
    }

    private static long offset(int page, int size) {
        return (long) Math.max(0, page) * limit(size);
    }

    private static Instant instant(ResultSet rs, String field) throws SQLException {
        return rs.getObject(field, OffsetDateTime.class).toInstant();
    }

    record Amounts(BigDecimal subtotal, BigDecimal tax, BigDecimal total) {}
    private record Head(UUID id, UUID branchId, UUID supplierId, String supplierName, String orderNumber,
                        String status, BigDecimal orderedTotal, String notes, Instant createdAt) {}
    private record LockedOrder(String status, UUID supplierId) {}
    private record ReceiptChange(OrderLine line, BigDecimal quantity, BigDecimal receivedQuantity,
                                 BigDecimal tax, BigDecimal total) {}
    private record ReceiptFingerprint(UUID actor, PostReceipt request) {}
}
