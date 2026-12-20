package com.businessos.finance;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import com.businessos.finance.FinanceDtos.*;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

import static com.businessos.identity.TenantRole.ROLE_BRANCH_MANAGER;
import static com.businessos.identity.TenantRole.ROLE_OWNER;

@Service
public class FinanceService {
    private static final ZoneId BUSINESS_ZONE=ZoneId.of("Africa/Cairo");
    private static final BigDecimal LIMIT=new BigDecimal("999999999999999.9999");
    private static final BigDecimal ZERO=BigDecimal.ZERO.setScale(4);
    private static final String PAYMENT_COLS="""
        SELECT p.*, EXISTS(SELECT 1 FROM payments r
           WHERE r.tenant_id=p.tenant_id AND r.reverses_payment_id=p.id) AS has_reversal FROM payments p
        """;
    private static final String OBLIGATIONS="""
        SELECT id, 'PURCHASE' AS kind, total_amount-paid_amount AS due, created_at FROM purchase_invoices
        WHERE tenant_id=? AND branch_id=? AND supplier_id=? AND status='POSTED'
        UNION ALL
        SELECT p.id, 'OPENING_PAYABLE' AS kind, p.amount-p.paid_amount AS due, b.created_at
        FROM opening_payables p JOIN opening_balance_batches b ON b.tenant_id=p.tenant_id AND b.id=p.batch_id
        WHERE p.tenant_id=? AND p.branch_id=? AND p.supplier_id=?
        """;

    private final JdbcTemplate db;
    private final SessionContext sessions;
    private final BranchAuthorizationService branches;
    private final IdempotencyService idempotency;

    public FinanceService(JdbcTemplate db, SessionContext sessions, BranchAuthorizationService branches,
                          IdempotencyService idempotency) {
        this.db=db; this.sessions=sessions; this.branches=branches; this.idempotency=idempotency;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Day day(UUID branchId, LocalDate date) {
        var actor=financeActor(branchId,false);
        validateDate(date);
        return render(actor.tenantId(),branchId,date);
    }

    @Transactional(readOnly=true)
    public List<Event> history(UUID branch, LocalDate date, int page, int size) {
        var actor=financeActor(branch,false);
        validateDate(date);
        return history(actor.tenantId(),branch,date,page,size);
    }

    @Transactional
    public Day count(RecordCount input, String key) {
        var actor=financeActor(input.branchId(),true);
        validateDate(input.date());
        return idempotency.execute(actor.tenantId(),"FIN_COUNT_"+actor.userId(),requiredKey(key),input,()->{
            UUID tenant=actor.tenantId(), branch=input.branchId();
            lockDay(tenant,branch,input.date());
            Day previous=render(tenant,branch,input.date());
            var snapshot=snapshot(tenant,branch,input.date());
            String reason=clean(input.reason());
            if (reason==null && (previous.reportedCash()!=null || differs(input.actualCash(),snapshot.cash())
                    || differs(input.actualNonCash(),snapshot.nonCash()))) {
                throw BusinessException.badRequest("RECONCILIATION_REASON_REQUIRED","اكتب سبب الفرق أو إعادة العد");
            }
            insertEvent(actor,branch,input.date(),"COUNT",null,snapshot,input.actualCash(),input.actualNonCash(),reason);
            return render(tenant,branch,input.date());
        },Day.class);
    }

    @Transactional
    public Day review(Review input, String key) {
        var actor=owner(input.branchId());
        validateDate(input.date());
        return idempotency.execute(actor.tenantId(),"FIN_REVIEW_"+actor.userId(),requiredKey(key),input,()->{
            UUID tenant=actor.tenantId(), branch=input.branchId();
            lockDay(tenant,branch,input.date());
            var snapshot=snapshot(tenant,branch,input.date());
            var history=history(tenant,branch,input.date(),0,1);
            if (history.isEmpty()) throw BusinessException.conflict("RECONCILIATION_COUNT_REQUIRED","سجّل العد أولاً");
            Event latest=history.getFirst();
            if (!current(latest,snapshot))
                throw BusinessException.conflict("RECONCILIATION_STALE","سجّل عدًا جديدًا بعد الحركات الجديدة ثم راجع الفرق");
            if (!latest.eventType().equals("COUNT"))
                throw BusinessException.conflict("RECONCILIATION_ALREADY_REVIEWED","العد الحالي تمت مراجعته بالفعل");
            insertEvent(actor,branch,input.date(),"REVIEW",latest.id(),snapshot,latest.actualCash(),
                        latest.actualNonCash(),input.reason().strip());
            return render(tenant,branch,input.date());
        },Day.class);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public SupplierPayments supplierPayments(UUID branch, UUID supplier, int page, int size) {
        var actor=financeActor(branch,false);
        UUID tenant=actor.tenantId();
        requireSupplier(tenant,supplier,false,false);
        return new SupplierPayments(branch,supplier,due(tenant,branch,supplier),
            db.query(PAYMENT_COLS+"""
                WHERE p.tenant_id=? AND p.branch_id=? AND p.party_type='SUPPLIER' AND p.party_id=?
                ORDER BY p.created_at DESC,p.id DESC LIMIT ? OFFSET ?
                """,FinanceService::payment,tenant,branch,supplier,limit(size),offset(page,size)));
    }

    @Transactional
    public Payment pay(Pay input,String key) {
        var actor=financeActor(input.branchId(),true);
        UUID tenant=actor.tenantId(), branch=input.branchId(), supplier=input.supplierId();
        return idempotency.execute(tenant,"FIN_SUPPLIER_PAY_"+actor.userId(),requiredKey(key),input,()->{
            // Serialize purchases, allocation and reversal against the same supplier balance.
            BigDecimal balance=requireSupplier(tenant,supplier,true,true);
            BigDecimal amount=input.amount();
            var open=obligations(tenant,branch,supplier);
            BigDecimal branchDue=open.stream().map(Obligation::due).reduce(ZERO,BigDecimal::add);
            if (amount.compareTo(branchDue)>0 || amount.compareTo(balance)>0)
                throw BusinessException.conflict("SUPPLIER_PAYMENT_EXCEEDS_DUE","المبلغ أكبر من الرصيد المستحق للمورد في الفرع");
            Drawer drawer=input.method()==Method.CASH ? requireDrawer(tenant,branch,null) : null;
            if (drawer!=null && drawer.balance().compareTo(amount)<0)
                throw BusinessException.conflict("INSUFFICIENT_DRAWER_BALANCE","رصيد الخزنة لا يكفي لهذا الدفع");
            UUID id=insertPayment(actor,branch,supplier,drawer,"OUTBOUND",input.method(),amount,clean(input.referenceNote()),null);
            BigDecimal remaining=amount;
            for (Obligation target:open) {
                if (remaining.signum()==0) break;
                BigDecimal applied=remaining.min(target.due());
                updateAllocated(tenant,branch,supplier,target.kind(),target.id(),applied);
                insertAllocation(tenant,id,target.kind(),target.id(),applied);
                remaining=remaining.subtract(applied);
            }
            if (remaining.signum()!=0) throw new IllegalStateException("Supplier allocation incomplete");
            setSupplierBalance(tenant,supplier,balance.subtract(amount));
            if (drawer!=null) movement(actor,branch,drawer,id,amount.negate(),clean(input.referenceNote()));
            return payment(tenant,branch,id);
        },Payment.class);
    }

    @Transactional
    public Payment reverse(UUID id, Reverse input,String key) {
        var actor=owner(input.branchId());
        UUID tenant=actor.tenantId(),branch=input.branchId();
        return idempotency.execute(tenant,"FIN_SUPPLIER_REVERSE_"+actor.userId(),requiredKey(key),
            new ReverseFingerprint(id,input),()->{
                Payment original=payment(tenant,branch,id);
                if (!original.direction().equals("OUTBOUND") || original.reversesPaymentId()!=null)
                    throw BusinessException.conflict("PAYMENT_NOT_REVERSIBLE","هذا السجل ليس دفعة مورد أصلية");
                UUID supplier=original.supplierId();
                BigDecimal balance=requireSupplier(tenant,supplier,true,false);
                if (payment(tenant,branch,id).reversed())
                    throw BusinessException.conflict("PAYMENT_ALREADY_REVERSED","تم عكس هذه الدفعة بالفعل");
                var allocation=db.query("""
                    SELECT target_type,target_id,allocated_amount FROM payment_allocations
                    WHERE tenant_id=? AND payment_id=? ORDER BY target_type,target_id
                    """,(r,n)->new Applied(r.getString(1),r.getObject(2,UUID.class),r.getBigDecimal(3)),tenant,id);
                if (differs(allocation.stream().map(Applied::amount).reduce(ZERO,BigDecimal::add),original.amount()))
                    throw BusinessException.conflict("PAYMENT_HISTORY_INCOMPATIBLE","هذه الدفعة لا تحتوي على توزيع مالي قابل للعكس");
                UUID drawerId=db.query("SELECT cash_account_id FROM payments WHERE tenant_id=? AND branch_id=? AND id=?",
                    (r,n)->r.getObject(1,UUID.class),tenant,branch,id).getFirst();
                if (original.method()==Method.CASH && drawerId==null)
                    throw BusinessException.conflict("PAYMENT_HISTORY_INCOMPATIBLE","الدفعة النقدية الأصلية لا ترتبط بخزنة");
                Drawer drawer=original.method()==Method.CASH ? requireDrawer(tenant,branch,drawerId) : null;
                // A correction reverses the accounting entry only; user records it only when cash was recovered or never left.
                UUID reversal=insertPayment(actor,branch,supplier,drawer,"INBOUND",original.method(),
                        original.amount(),input.reason().strip(),id);
                for (Applied a:allocation) {
                    updateAllocated(tenant,branch,supplier,a.kind(),a.id(),a.amount().negate());
                    insertAllocation(tenant,reversal,a.kind(),a.id(),a.amount());
                }
                setSupplierBalance(tenant,supplier,balance.add(original.amount()));
                if (drawer!=null) movement(actor,branch,drawer,reversal,original.amount(),input.reason().strip());
                return payment(tenant,branch,reversal);
            },Payment.class);
    }

    private Day render(UUID tenant, UUID branch, LocalDate date) {
        Snapshot snapshot=snapshot(tenant,branch,date);
        var entries=history(tenant,branch,date,0,50);
        if(entries.isEmpty()) return new Day(branch,date,snapshot.cash(),snapshot.nonCash(),null,null,null,null,
                "UNCOUNTED",null,List.of());
        Event latest=entries.getFirst();
        boolean review=latest.eventType().equals("REVIEW");
        var cashDiff=latest.actualCash().subtract(snapshot.cash());
        var nonCashDiff=latest.actualNonCash().subtract(snapshot.nonCash());
        String status=!current(latest,snapshot) ? "STALE" : review ? "REVIEWED" :
                cashDiff.signum()==0 && nonCashDiff.signum()==0 ? "MATCHED" : "DIFFERENCE";
        return new Day(branch,date,snapshot.cash(),snapshot.nonCash(),latest.actualCash(),latest.actualNonCash(),
                cashDiff,nonCashDiff,status,review ? latest.reason() : null,entries);
    }

    private Snapshot snapshot(UUID tenant, UUID branch, LocalDate date) {
        OffsetDateTime start=date.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        OffsetDateTime end=date.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime();
        return db.queryForObject("""
           WITH movements AS (
             SELECT COALESCE(SUM(m.signed_amount),0) AS balance,COUNT(*) AS hits
             FROM cash_movements m JOIN cash_accounts a ON m.tenant_id=a.tenant_id AND m.cash_account_id=a.id
             WHERE m.tenant_id=? AND m.branch_id=? AND a.account_type='CASH_DRAWER' AND m.created_at<?
           ), openings AS (
             SELECT COALESCE(SUM(CASE WHEN EXISTS (
                 SELECT 1 FROM cash_movements m WHERE m.tenant_id=a.tenant_id AND m.cash_account_id=a.id
                   AND m.movement_type='OPENING_BALANCE' AND m.created_at<?
             ) THEN 0 ELSE a.opening_balance END),0) AS balance,COUNT(*) AS hits
             FROM cash_accounts a WHERE a.tenant_id=? AND a.branch_id=? AND a.account_type='CASH_DRAWER' AND a.created_at<?
           ), noncash AS (
             SELECT COALESCE(SUM(CASE WHEN direction='INBOUND' THEN amount ELSE -amount END),0) AS balance,COUNT(*) AS hits
             FROM payments WHERE tenant_id=? AND branch_id=? AND payment_method<>'CASH' AND status='POSTED'
               AND created_at>=? AND created_at<?
           )
           SELECT movements.balance+openings.balance, noncash.balance, movements.hits+openings.hits+noncash.hits
           FROM movements,openings,noncash
           """,(r,n)->new Snapshot(r.getBigDecimal(1),r.getBigDecimal(2),r.getLong(3)),
           tenant,branch,end,end,tenant,branch,end,tenant,branch,start,end);
    }

    private void insertEvent(AuthenticatedUser actor, UUID branch,LocalDate date,String kind,UUID count,
                             Snapshot s, BigDecimal ac,BigDecimal an,String reason) {
        db.update("""
            INSERT INTO finance_reconciliation_events(id,tenant_id,branch_id,business_date,event_type,count_event_id,
                     expected_cash,expected_noncash,actual_cash,actual_noncash,source_count,reason,created_by)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,UUID.randomUUID(),actor.tenantId(),branch,date,kind,count,s.cash(),s.nonCash(),ac,an,s.sourceCount(),
            reason,actor.userId());
    }

    private List<Event> history(UUID tenant,UUID branch,LocalDate date,int page,int size) {
        return db.query("""
            SELECT * FROM finance_reconciliation_events WHERE tenant_id=? AND branch_id=? AND business_date=?
            ORDER BY event_sequence DESC LIMIT ? OFFSET ?
            """,(r,n)-> new Event(uuid(r,"id"),r.getString("event_type"),uuid(r,"count_event_id"),
              r.getBigDecimal("expected_cash"),r.getBigDecimal("expected_noncash"),
              r.getBigDecimal("actual_cash"),r.getBigDecimal("actual_noncash"),r.getLong("source_count"),
              r.getString("reason"),uuid(r,"created_by"),instant(r,"created_at")),tenant,branch,date,limit(size),offset(page,size));
    }

    private void lockDay(UUID tenant, UUID branch, LocalDate date) {
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))",Object.class,"FIN_DAY:"+tenant+":"+branch+":"+date);
    }

    private static boolean current(Event event,Snapshot s) {
        return event.sourceCount()==s.sourceCount() && !differs(event.expectedCash(),s.cash()) &&
                !differs(event.expectedNonCash(),s.nonCash());
    }

    private AuthenticatedUser financeActor(UUID branch,boolean write) {
        var actor=sessions.requireRoles(ROLE_OWNER,ROLE_BRANCH_MANAGER);
        branches.requireBranchAccess(actor,branch,write);
        return actor;
    }

    private AuthenticatedUser owner(UUID branch) {
        var actor=sessions.requireRoles(ROLE_OWNER);
        branches.requireActiveBranchAccess(actor,branch);
        return actor;
    }

    private static void validateDate(LocalDate date) {
        if (date.isBefore(LocalDate.of(2000,1,1)) || date.isAfter(LocalDate.now(BUSINESS_ZONE)))
            throw BusinessException.badRequest("FINANCE_DATE_INVALID","تاريخ التسوية خارج النطاق المسموح");
    }

    private BigDecimal requireSupplier(UUID tenant,UUID supplier,boolean lock,boolean active) {
        return db.query("SELECT current_balance FROM suppliers WHERE tenant_id=? AND id=?"+(active?" AND is_active":"")+(lock?" FOR UPDATE":""),
                (r,n)->r.getBigDecimal(1),tenant,supplier).stream().findFirst()
                .orElseThrow(()->BusinessException.notFound("SUPPLIER_NOT_FOUND","المورد غير موجود أو غير نشط"));
    }

    private void setSupplierBalance(UUID tenant,UUID supplier,BigDecimal balance) {
        bounded(balance);
        db.update("UPDATE suppliers SET current_balance=?,updated_at=NOW() WHERE tenant_id=? AND id=?",balance,tenant,supplier);
    }

    private List<Obligation> obligations(UUID tenant,UUID branch,UUID supplier) {
        return db.query("SELECT * FROM ("+OBLIGATIONS+") x WHERE due>0 ORDER BY created_at,kind,id",
            (r,n)->new Obligation(uuid(r,"id"),r.getString("kind"),r.getBigDecimal("due")),
            tenant,branch,supplier,tenant,branch,supplier);
    }

    private BigDecimal due(UUID tenant,UUID branch,UUID supplier) {
        return db.queryForObject("SELECT COALESCE(SUM(due),0) FROM ("+OBLIGATIONS+") x",
                BigDecimal.class,tenant,branch,supplier,tenant,branch,supplier);
    }

    private void updateAllocated(UUID tenant,UUID branch,UUID supplier,String kind,UUID id,BigDecimal delta) {
        boolean purchase=kind.equals("PURCHASE");
        if (!purchase && !kind.equals("OPENING_PAYABLE")) throw new IllegalStateException("Unknown supplier allocation");
        String table=purchase?"purchase_invoices":"opening_payables";
        String amount=purchase?"total_amount":"amount";
        int affected=db.update("UPDATE "+table+" SET paid_amount=paid_amount+? WHERE tenant_id=? AND branch_id=? AND supplier_id=? AND id=? "+
            "AND paid_amount+? BETWEEN 0 AND "+amount+(purchase?" AND status='POSTED'":""),
            delta,tenant,branch,supplier,id,delta);
        if (affected!=1) throw BusinessException.conflict("SUPPLIER_DOCUMENT_CHANGED","تغيّر رصيد مستند المورد؛ راجع البيانات ثم أعد المحاولة");
    }

    private void insertAllocation(UUID tenant,UUID id,String kind,UUID target,BigDecimal amount) {
        db.update("""
            INSERT INTO payment_allocations(tenant_id,payment_id,target_type,target_id,allocated_amount)
            VALUES (?,?,?,?,?)
            """,tenant,id,kind,target,amount);
    }

    private Drawer requireDrawer(UUID tenant,UUID branch,UUID id) {
        return db.query("""
            SELECT id,current_balance FROM cash_accounts WHERE tenant_id=? AND branch_id=?
             AND account_type='CASH_DRAWER' AND is_active
            """+(id==null?" AND is_default":" AND id=?")+" FOR UPDATE",
            (r,n)->new Drawer(uuid(r,"id"),r.getBigDecimal("current_balance")),
            id==null?new Object[]{tenant,branch}:new Object[]{tenant,branch,id}).stream().findFirst()
            .orElseThrow(()->BusinessException.conflict("DRAWER_REQUIRED","لا توجد خزنة نشطة لهذه العملية النقدية"));
    }

    private UUID insertPayment(AuthenticatedUser actor, UUID branch, UUID supplier, Drawer drawer, String direction,
                               Method method, BigDecimal amount,String note,UUID reverses) {
        UUID id=UUID.randomUUID();
        db.update("""
            INSERT INTO payments(id,tenant_id,branch_id,cash_account_id,direction,party_type,party_id,payment_method,
               amount,unallocated_amount,reference_note,created_by,reverses_payment_id)
            VALUES(?,?,?,?,?,'SUPPLIER',?,?,?,0,?,?,?)
            """,id,actor.tenantId(),branch,drawer==null?null:drawer.id(),direction,supplier,method.name(),amount,note,
            actor.userId(),reverses);
        return id;
    }

    private void movement(AuthenticatedUser actor,UUID branch,Drawer drawer,UUID payment,BigDecimal amount,String note) {
        BigDecimal result=drawer.balance().add(amount);
        bounded(result);
        db.update("UPDATE cash_accounts SET current_balance=?,updated_at=NOW() WHERE tenant_id=? AND branch_id=? AND id=?",
            result,actor.tenantId(),branch,drawer.id());
        db.update("""
            INSERT INTO cash_movements(tenant_id,branch_id,cash_account_id,movement_type,amount,signed_amount,
                        balance_after,reference_type,reference_id,notes,created_by)
            VALUES (?,?,?,?,?,?,?,'SUPPLIER_PAYMENT',?,?,?)
            """,actor.tenantId(),branch,drawer.id(),amount.signum()>0?"INFLOW":"OUTFLOW",amount.abs(),amount,result,
             payment,note,actor.userId());
    }

    private Payment payment(UUID tenant,UUID branch,UUID id) {
        return db.query(PAYMENT_COLS+" WHERE p.tenant_id=? AND p.branch_id=? AND p.id=? AND p.party_type='SUPPLIER'",
            FinanceService::payment,tenant,branch,id).stream().findFirst()
            .orElseThrow(()->BusinessException.notFound("PAYMENT_NOT_FOUND","الدفعة غير موجودة"));
    }

    private static Payment payment(ResultSet r,int n) throws SQLException {
        return new Payment(uuid(r,"id"),uuid(r,"branch_id"),uuid(r,"party_id"),r.getBigDecimal("amount"),
                Method.valueOf(r.getString("payment_method")),r.getString("direction"),r.getString("reference_note"),
                uuid(r,"reverses_payment_id"),r.getBoolean("has_reversal"),uuid(r,"created_by"),instant(r,"created_at"));
    }
    private static UUID uuid(ResultSet r,String col) throws SQLException { return r.getObject(col,UUID.class); }
    private static Instant instant(ResultSet r,String col) throws SQLException { return r.getObject(col,OffsetDateTime.class).toInstant(); }
    private static boolean differs(BigDecimal first,BigDecimal second) { return first.compareTo(second)!=0; }
    private static String clean(String s) { return s==null||s.isBlank()?null:s.strip(); }
    private static String requiredKey(String s) {
        if (clean(s)==null) throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED","مفتاح تكرار العملية مطلوب");
        return s;
    }
    private static int limit(int s){ return Math.max(1,Math.min(s,100)); }
    private static long offset(int p,int s){ return (long)Math.max(p,0)*limit(s); }
    private static void bounded(BigDecimal value) {
        if (value.abs().compareTo(LIMIT)>0)
            throw BusinessException.conflict("FINANCE_AMOUNT_TOO_LARGE","القيمة تتجاوز الحد المالي المسموح");
    }
    private record Snapshot(BigDecimal cash,BigDecimal nonCash,long sourceCount){}
    private record Drawer(UUID id,BigDecimal balance){}
    private record Obligation(UUID id,String kind,BigDecimal due){}
    private record Applied(String kind,UUID id,BigDecimal amount){}
    private record ReverseFingerprint(UUID originalId,Reverse request){}
}
