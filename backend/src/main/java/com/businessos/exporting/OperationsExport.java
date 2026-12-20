package com.businessos.exporting;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.common.ApiResponse;
import com.businessos.common.BusinessException;
import com.businessos.identity.SessionContext;
import com.businessos.identity.TenantRole;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/exports")
public class OperationsExport {
    private final OperationsSnapshot snapshots;

    public OperationsExport(OperationsSnapshot snapshots) {
        this.snapshots = snapshots;
    }

    @GetMapping("/customer-statement")
    public ResponseEntity<ApiResponse<OperationsSnapshot.Statement>> statement(@RequestParam UUID branchId,
                                                                                @RequestParam UUID customerId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(snapshots.statement(branchId, customerId)));
    }

    @GetMapping("/operations")
    public ResponseEntity<ApiResponse<OperationsSnapshot.Snapshot>> export(@RequestParam UUID branchId,
                                                                            @RequestParam LocalDate from) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.ok(snapshots.read(branchId, from)));
    }
}

@Service
class OperationsSnapshot {
    static final int MAX_PER_SECTION = 5000;
    record Snapshot(int formatVersion, UUID branchId, String branchCode, Instant exportedAt, LocalDate historyFrom,
                    Map<String, List<Map<String, Object>>> datasets) {}
    private final SessionContext sessions;
    private final BranchAuthorizationService access;
    private final JdbcTemplate jdbc;

    OperationsSnapshot(SessionContext sessions, BranchAuthorizationService access, JdbcTemplate jdbc) {
        this.sessions=sessions;
        this.access=access;
        this.jdbc=jdbc;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 25)
    public Snapshot read(UUID branchId, LocalDate from) {
        var actor=sessions.requireRoles(TenantRole.ROLE_OWNER);
        var branch=access.requireBranchAccess(actor, branchId, false);
        var zone=ZoneId.of("Africa/Cairo");
        var today=LocalDate.now(zone);
        if (from == null || from.isAfter(today) || from.isBefore(today.minusYears(10))) {
            throw BusinessException.badRequest("EXPORT_DATE", "اختار تاريخ بداية صالحًا من آخر عشر سنوات");
        }
        var tenant=actor.tenantId();
        var since=Timestamp.from(from.atStartOfDay(zone).toInstant());
        var sets=new LinkedHashMap<String,List<Map<String,Object>>>();
        // Explicit projections, scoped by tenant, then branch for all operating movements.
        sets.put("catalog", rows("SELECT id,sku,name_ar,name_en,barcode,unit_of_measure,default_cost_price,selling_price,is_active FROM products WHERE tenant_id=? ORDER BY sku,id",tenant));
        sets.put("customers", rows("SELECT id,name_ar,name_en,is_active FROM wholesale_customers WHERE tenant_id=? ORDER BY id",tenant));
        sets.put("suppliers", rows("SELECT id,name_ar,name_en,is_active FROM suppliers WHERE tenant_id=? ORDER BY id",tenant));
        sets.put("stockBalances", rows("SELECT id,product_id,quantity_on_hand,weighted_avg_cost,updated_at FROM stock_balances WHERE tenant_id=? AND branch_id=? ORDER BY id",tenant,branchId));
        sets.put("stockMovements", rows("SELECT id,product_id,movement_type,quantity_delta,unit_cost,balance_after,reference_type,reference_id,created_at FROM stock_movements WHERE tenant_id=? AND branch_id=? AND created_at>=? ORDER BY created_at,id",tenant,branchId,since));
        sets.put("sales",rows("SELECT id,customer_id,document_number,total_amount,paid_amount,returned_amount,created_at FROM wholesale_sales WHERE tenant_id=? AND branch_id=? AND created_at>=? ORDER BY created_at,id",tenant,branchId,since));
        sets.put("purchaseInvoices",rows("SELECT id,supplier_id,invoice_number,total_amount,paid_amount,created_at FROM purchase_invoices WHERE tenant_id=? AND branch_id=? AND created_at>=? ORDER BY created_at,id",tenant,branchId,since));
        sets.put("branchPayments",rows("SELECT id,party_type,party_id,direction,payment_method,amount,status,created_at FROM payments WHERE tenant_id=? AND branch_id=? AND created_at>=? ORDER BY created_at,id",tenant,branchId,since));
        sets.put("openingReceivables",rows("SELECT id,customer_id,reference,due_date,amount,paid_amount FROM opening_receivables WHERE tenant_id=? AND branch_id=? ORDER BY id",tenant,branchId));
        sets.put("openingPayables",rows("SELECT id,supplier_id,reference,due_date,amount,paid_amount FROM opening_payables WHERE tenant_id=? AND branch_id=? ORDER BY id",tenant,branchId));
        return new Snapshot(1,branchId,branch.getCode(),Instant.now(),from,sets);
    }

    record Statement(UUID branchId, String branchName, UUID customerId, String customerName, Instant generatedAt,
                     String amountDue, List<Map<String,Object>> documents) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 25)
    public Statement statement(UUID branchId, UUID customerId) {
        var actor=sessions.requireRoles(TenantRole.ROLE_OWNER,TenantRole.ROLE_BRANCH_MANAGER);
        var branch=access.requireActiveBranchAccess(actor,branchId);
        var tenant=actor.tenantId();
        var names=jdbc.queryForList("SELECT name_ar FROM wholesale_customers WHERE tenant_id=? AND id=?",String.class,tenant,customerId);
        if (names.isEmpty()) throw BusinessException.notFound("CUSTOMER_NOT_FOUND", "العميل غير موجود");
        var documents=rows("""
            SELECT * FROM (
              SELECT 'OPENING' AS source,id,reference,created_at,due_date,amount,paid_amount,amount-paid_amount AS due_amount
              FROM opening_receivables WHERE tenant_id=? AND branch_id=? AND customer_id=?
              UNION ALL
              SELECT 'SALE',id,document_number,created_at,NULL::date,total_amount-returned_amount,paid_amount,
                     total_amount-paid_amount-returned_amount
              FROM wholesale_sales WHERE tenant_id=? AND branch_id=? AND customer_id=? AND total_amount>0
            ) docs ORDER BY created_at,id
            """,tenant,branchId,customerId,tenant,branchId,customerId);
        var due=documents.stream().map(d->new BigDecimal((String)d.get("due_amount"))).reduce(BigDecimal.ZERO,BigDecimal::add);
        return new Statement(branchId,branch.getNameAr(),customerId,names.getFirst(),Instant.now(),due.toPlainString(),documents);
    }

    private List<Map<String,Object>> rows(String sql, Object... args) {
        // Query text is a compile-time constant at every call site. All values are bound.
        var results=jdbc.queryForList(sql+" LIMIT "+(MAX_PER_SECTION+1),args);
        if (results.size() > MAX_PER_SECTION) {
            throw BusinessException.badRequest("EXPORT_SECTION_TOO_LARGE", "بيانات التصدير تتجاوز الحد المسموح. اختار تاريخًا أقرب، أو اطلب نسخة احتياطية مستقلة");
        }
        results.forEach(row->row.replaceAll((key,value)->value instanceof BigDecimal decimal ? decimal.toPlainString() : value instanceof java.sql.Date day ? day.toLocalDate().toString() : value instanceof Timestamp stamp ? stamp.toInstant().toString() : value));
        return results;
    }
}
