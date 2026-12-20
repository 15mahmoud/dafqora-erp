package com.businessos.onboarding;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import com.businessos.identity.SessionContext;
import com.businessos.onboarding.OpeningDtos.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static com.businessos.identity.TenantRole.ROLE_OWNER;

@Service
public class OpeningReceiptService {
    private static final BigDecimal LIMIT = new BigDecimal("999999999999999.9999");
    private final JdbcTemplate jdbc;
    private final BranchAuthorizationService branches;
    private final SessionContext sessions;
    private final IdempotencyService idempotency;

    public OpeningReceiptService(JdbcTemplate jdbc, BranchAuthorizationService branches,
                                 SessionContext sessions, IdempotencyService idempotency) {
        this.jdbc = jdbc;
        this.branches = branches;
        this.sessions = sessions;
        this.idempotency = idempotency;
    }

    @Transactional(readOnly = true)
    public List<Payment> history(String kind, UUID id, UUID branch, int page) {
        var actor = sessions.requireRoles(ROLE_OWNER);
        branches.requireBranchAccess(actor, branch, false);
        if (page < 0 || page > 10000) throw BusinessException.badRequest("OPENING_INVALID_PAGE", "صفحة غير صالحة");
        var type = "receivables".equals(kind) ? Kind.AR : Kind.AP;
        Debt debt = requiredDebt(actor.tenantId(), branch, id, type, false);
        return jdbc.query("""
                SELECT p.id,p.payment_method,p.reference_note,p.status,p.created_at,a.allocated_amount
                FROM payment_allocations a JOIN payments p ON p.tenant_id=a.tenant_id AND p.id=a.payment_id
                WHERE a.tenant_id=? AND p.branch_id=? AND p.party_type=? AND p.party_id=?
                      AND a.target_type=? AND a.target_id=?
                ORDER BY p.created_at DESC,p.id DESC LIMIT 100 OFFSET ?
                """, (rs, row) -> new Payment(rs.getObject("id", UUID.class), rs.getBigDecimal("allocated_amount"),
                PaymentMethod.valueOf(rs.getString("payment_method")), rs.getString("reference_note"),
                rs.getString("status"), rs.getObject("created_at", OffsetDateTime.class)),
                actor.tenantId(), branch, type.partyType, debt.partyId(), type.targetType, id, page * 100);
    }

    @Transactional
    public Receipt receive(UUID id, String key, ReceiptRequest request) {
        UUID branch = request.branchId();
        var actor = sessions.requireRoles(ROLE_OWNER);
        branches.requireActiveBranchAccess(actor, branch);
        UUID tenant = actor.tenantId();
        if (key == null || key.isBlank()) {
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "مفتاح الطلب مطلوب");
        }
        requiredDebt(tenant, branch, id, Kind.AR, false);
        return idempotency.execute(tenant, "opening-receipt:" + id, key,
                List.of(actor.userId(), request), () -> {
                    var before = requiredDebt(tenant, branch, id, Kind.AR, true);
                    var amount = request.amount().setScale(4, RoundingMode.UNNECESSARY);
                    if (amount.compareTo(before.outstanding()) > 0) {
                        throw BusinessException.conflict("PAYMENT_EXCEEDS_DUE", "المبلغ أكبر من الرصيد الافتتاحي المتبقي");
                    }
                    var drawer = request.method() == PaymentMethod.CASH ? lockDrawer(tenant, branch) : null;
                    var paymentId = UUID.randomUUID();
                    var note = request.referenceNote() == null ? null : request.referenceNote().strip();
                    var payment = jdbc.queryForObject("""
                            INSERT INTO payments (id,tenant_id,branch_id,cash_account_id,direction,party_type,
                              party_id,payment_method,amount,unallocated_amount,reference_note,created_by)
                            VALUES (?,?,?,?,'INBOUND','CUSTOMER',?,?,?,0,?,?) RETURNING status,created_at
                            """, (rs, n) -> new Payment(paymentId, amount, request.method(), note,
                            rs.getString("status"), rs.getObject("created_at", OffsetDateTime.class)),
                            paymentId, tenant, branch, drawer == null ? null : drawer.id(),
                            before.partyId(), request.method().name(), amount, note, actor.userId());
                    jdbc.update("""
                            INSERT INTO payment_allocations (tenant_id,payment_id,target_type,target_id,allocated_amount)
                            VALUES (?,?,'OPENING_RECEIVABLE',?,?)
                            """, tenant, paymentId, id, amount);
                    if (drawer != null) {
                        var after = drawer.balance().add(amount);
                        if (after.compareTo(LIMIT) > 0) throw BusinessException.conflict("CASH_LIMIT_EXCEEDED", "الرصيد يتجاوز حد الخزنة");
                        jdbc.update("UPDATE cash_accounts SET current_balance=?,updated_at=NOW() WHERE tenant_id=? AND branch_id=? AND id=?",
                                after, tenant, branch, drawer.id());
                        jdbc.update("""
                                INSERT INTO cash_movements (tenant_id,branch_id,cash_account_id,movement_type,amount,
                                  signed_amount,balance_after,reference_type,reference_id,notes,created_by)
                                VALUES (?,?,?,'INFLOW',?,?,?,'OPENING_AR_PAYMENT',?,?,?)
                                """, tenant, branch, drawer.id(), amount, amount, after, paymentId, note, actor.userId());
                    }
                    jdbc.update("""
                            UPDATE opening_receivables SET paid_amount=paid_amount+?
                            WHERE tenant_id=? AND branch_id=? AND id=?
                            """, amount, tenant, branch, id);
                    return new Receipt(requiredDebt(tenant, branch, id, Kind.AR, false), payment);
                }, Receipt.class);
    }

    private Drawer lockDrawer(UUID tenant, UUID branch) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))", Object.class, "cash-drawer:" + tenant + ":" + branch);
        jdbc.update("""
                INSERT INTO cash_accounts (tenant_id,branch_id,name_ar,account_type,is_default)
                VALUES (?,?,'الخزنة الرئيسية','CASH_DRAWER',TRUE)
                ON CONFLICT (tenant_id,branch_id) WHERE is_default=TRUE DO NOTHING
                """, tenant, branch);
        return jdbc.query("""
                SELECT id,current_balance FROM cash_accounts WHERE tenant_id=? AND branch_id=? AND is_default
                AND is_active AND account_type='CASH_DRAWER' FOR UPDATE
                """, (rs, n) -> new Drawer(rs.getObject("id", UUID.class), rs.getBigDecimal("current_balance")), tenant, branch)
                .stream().findFirst().orElseThrow(() ->
                        BusinessException.conflict("CASH_DRAWER_UNAVAILABLE", "الخزنة الرئيسية غير متاحة"));
    }

    private Debt requiredDebt(UUID tenant, UUID branch, UUID id, Kind kind, boolean lock) {
        return jdbc.query("""
                SELECT id, %s AS party_id, reference, due_date, amount, paid_amount, amount-paid_amount AS outstanding
                FROM %s WHERE tenant_id=? AND branch_id=? AND id=?
                """.formatted(kind.partyColumn, kind.table) + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Debt(rs.getObject("id", UUID.class), rs.getObject("party_id", UUID.class),
                        rs.getString("reference"), rs.getObject("due_date", LocalDate.class), rs.getBigDecimal("amount"),
                        rs.getBigDecimal("paid_amount"), rs.getBigDecimal("outstanding")), tenant, branch, id)
                .stream().findFirst().orElseThrow(() ->
                        BusinessException.notFound("OPENING_DEBT_NOT_FOUND", "مستند الرصيد الافتتاحي غير موجود"));
    }

    private enum Kind {
        AR("opening_receivables", "customer_id", "CUSTOMER", "OPENING_RECEIVABLE"),
        AP("opening_payables", "supplier_id", "SUPPLIER", "OPENING_PAYABLE");

        final String table, partyColumn, partyType, targetType;
        Kind(String table, String partyColumn, String partyType, String targetType) {
            this.table = table;
            this.partyColumn = partyColumn;
            this.partyType = partyType;
            this.targetType = targetType;
        }
    }

    private record Drawer(UUID id, BigDecimal balance) {}
}
