package com.businessos.cyclecount;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.catalog.ProductEntity;
import com.businessos.catalog.ProductRepository;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import static com.businessos.cyclecount.CycleCountDtos.*;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import static com.businessos.identity.TenantRole.*;
import com.businessos.inventory.*;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class CycleCountService {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final SessionContext sessions;
    private final BranchAuthorizationService branches;
    private final InventoryLedgerEngine ledger;
    private final ProductRepository products;
    private final IdempotencyService idempotency;
    CycleCountService(JdbcTemplate db,SessionContext sessions,BranchAuthorizationService branches,
                      InventoryLedgerEngine ledger,ProductRepository products,IdempotencyService idempotency){
        this.db=db;this.named=new NamedParameterJdbcTemplate(db);this.sessions=sessions;this.branches=branches;this.ledger=ledger;
        this.products=products;this.idempotency=idempotency;
    }

    @Transactional(readOnly=true)
    public List<Count> list(UUID branch,int limit){
        var actor=staff();
        branches.requireBranchAccess(actor,branch,false);
        if(limit<1||limit>50) throw BusinessException.badRequest("INVALID_STOCK_COUNT_LIMIT","اختر من 1 إلى 50 عملية جرد");
        var heads=db.query("""
            SELECT * FROM stock_cycle_counts WHERE tenant_id=? AND branch_id=? ORDER BY created_at DESC,id DESC LIMIT ?
            """,this::head,actor.tenantId(),branch,limit);
        return heads.stream().map(h->view(actor.tenantId(),h)).toList();
    }
    @Transactional(readOnly=true)
    public Count get(UUID id){
        var actor=staff();
        var header=header(actor,id,false);
        return view(actor.tenantId(),header);
    }

    public Count start(Start request,String key){
        var actor=staff();
        branches.requireActiveBranchAccess(actor,request.branchId());
        if(key==null||key.isBlank()) throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED","يلزم إرسال مفتاح فريد لإنشاء الجرد");
        var unique=request.productIds().stream().distinct().sorted().toList();
        if(unique.size()!=request.productIds().size()) throw BusinessException.badRequest("DUPLICATE_COUNT_PRODUCT","لا تكرر نفس المنتج في الجرد");
        var normalized=new Start(request.branchId(),unique);
        UUID id=idempotency.execute(actor.tenantId(),"CYCLE_COUNT:"+actor.userId(),key,normalized,
            ()->open(actor,normalized),UUID.class);
        return view(actor.tenantId(),header(actor,id,false));
    }
    private UUID open(AuthenticatedUser actor,Start request){
        UUID tenant=actor.tenantId(), branch=request.branchId(),id=UUID.randomUUID();
        var snapshots=named.query("""
            SELECT p.id,p.name_ar,COALESCE(b.quantity_on_hand,0) AS quantity,
                (SELECT count(*) FROM stock_movements m
                WHERE m.tenant_id=p.tenant_id AND m.branch_id=:branch AND m.product_id=p.id) AS movements
            FROM products p LEFT JOIN stock_balances b
              ON b.tenant_id=p.tenant_id AND b.branch_id=:branch AND b.product_id=p.id
            WHERE p.tenant_id=:tenant AND p.is_active AND p.id IN (:products)
            """,Map.of("tenant",tenant,"branch",branch,"products",request.productIds()),
            (r,i)->new Snapshot(r.getObject("id",UUID.class),r.getString("name_ar"),r.getBigDecimal("quantity"),r.getLong("movements")));
        if(snapshots.size()!=request.productIds().size())
            throw BusinessException.notFound("PRODUCT_NOT_FOUND","منتج غير موجود أو غير نشط");
        db.update("INSERT INTO stock_cycle_counts (id,tenant_id,branch_id,count_date,created_by) VALUES(?,?,?,?,?)",
            id,tenant,branch,LocalDate.now(ZoneId.of("Africa/Cairo")),actor.userId());
        db.batchUpdate("""
            INSERT INTO stock_cycle_count_lines (tenant_id,branch_id,count_id,product_id,product_name,expected_quantity,expected_movement_count)
            VALUES (?,?,?,?,?,?,?)
            """, snapshots.stream().map(s->new Object[]{tenant,branch,id,s.productId(),s.name(),s.quantity(),s.movements()}).toList());
        return id;
    }

    public Count submit(UUID id,Submit request){
        var actor=staff();var h=header(actor,id,true);
        var expected=lines(actor.tenantId(),h);
        var actual=new HashMap<UUID,Actual>();
        for(var value:request.lines()){
            if(actual.put(value.productId(),value)!=null) throw badLines();
        }
        if(actual.size()!=expected.size() || expected.stream().anyMatch(x->!actual.containsKey(x.line().productId()))) throw badLines();
        if(h.status()==Status.SUBMITTED){
            boolean same=expected.stream().allMatch(x->{
                var l=x.line();var value=actual.get(l.productId());
                return l.actualQuantity().compareTo(value.actualQuantity())==0 && Objects.equals(l.reason(),trim(value.reason()));
            });
            if(same)return view(actor.tenantId(),h);
        }
        if(h.status()!=Status.DRAFT)throw wrongState();
        for(var x:expected){
            var l=x.line();var value=actual.get(l.productId());
            ledger.validateQuantityPrecision(product(actor.tenantId(),l.productId()),value.actualQuantity(),true);
            String reason=trim(value.reason());
            if(reason==null && l.expectedQuantity().compareTo(value.actualQuantity())!=0)
                throw BusinessException.badRequest("STOCK_COUNT_REASON_REQUIRED","اكتب سبب فرق الجرد لكل منتج غير مطابق");
            db.update("""
                UPDATE stock_cycle_count_lines SET actual_quantity=?,reason=? WHERE tenant_id=? AND branch_id=? AND count_id=? AND product_id=?
                """,value.actualQuantity(),reason,actor.tenantId(),h.branch(),id,l.productId());
        }
        db.update("UPDATE stock_cycle_counts SET status='SUBMITTED',submitted_at=now(),submitted_by=? WHERE tenant_id=? AND branch_id=? AND id=?",
            actor.userId(),actor.tenantId(),h.branch(),id);
        return view(actor.tenantId(),header(actor,id,false));
    }

    public Count approve(UUID id){
        var actor=reviewer(); UUID tenant=actor.tenantId();
        var h=header(actor,id,true);
        if(h.status()==Status.APPROVED)return view(tenant,h);
        if(h.status()!=Status.SUBMITTED)throw wrongState();

        var expected=lines(tenant,h).stream().sorted(Comparator.comparing(x->x.line().productId())).toList();
        var locked=new ArrayList<Locked>();
        // Same deterministic product order as sales and receipts. Hold all balance locks through the entire approval.
        for(var x:expected){
            var l=x.line();
            var p=product(tenant,l.productId());
            ledger.validateQuantityPrecision(p,l.actualQuantity(),true);
            var current=ledger.lockOrCreateBalance(tenant,h.branch(),l.productId());
            long history=db.queryForObject("SELECT count(*) FROM stock_movements WHERE tenant_id=? AND branch_id=? AND product_id=?",
                Long.class,tenant,h.branch(),l.productId());
            if(l.expectedQuantity().compareTo(current.getQuantityOnHand())!=0 || x.expectedMovementCount()!=history)
                throw BusinessException.conflict("STOCK_COUNT_STALE","تحرك رصيد أحد المنتجات منذ بدء الجرد. ارفض الطلب وابدأ جردًا جديدًا.");
            locked.add(new Locked(l,p,current.getWeightedAvgCost()));
        }
        for(var row:locked){
            var l=row.line();int sign=l.variance().signum();
            if(sign==0) continue;
            StockMovementEntity movement;
            if(sign>0){
                BigDecimal unitCost=row.wac().signum()>0?row.wac():row.product().getDefaultCostPrice();
                movement=ledger.recordIncoming(tenant,h.branch(),l.productId(),StockMovementType.ADJUSTMENT_IN,l.variance(),
                    unitCost,actor.userId(),"STOCK_CYCLE_COUNT",id,l.reason());
            }else{
                movement=ledger.recordOutgoing(tenant,h.branch(),l.productId(),StockMovementType.ADJUSTMENT_OUT,l.variance().abs(),
                    actor.userId(),"STOCK_CYCLE_COUNT",id,l.reason());
            }
            db.update("""
                UPDATE stock_cycle_count_lines SET movement_id=? WHERE tenant_id=? AND branch_id=? AND count_id=? AND product_id=?
                """,movement.getId(),tenant,h.branch(),id,l.productId());
        }
        finish(actor,h,Status.APPROVED,null);
        return view(tenant,header(actor,id,false));
    }

    public Count reject(UUID id,String reason){
        var actor=reviewer();var h=header(actor,id,true);
        if(h.status()==Status.REJECTED && Objects.equals(h.reviewNote(),trim(reason)))return view(actor.tenantId(),h);
        if(h.status()!=Status.DRAFT && h.status()!=Status.SUBMITTED)throw wrongState();
        finish(actor,h,Status.REJECTED,trim(reason));
        return view(actor.tenantId(),header(actor,id,false));
    }

    private void finish(AuthenticatedUser actor,Head h,Status status,String note){
        db.update("""
            UPDATE stock_cycle_counts SET status=?,reviewed_at=now(),reviewed_by=?,review_note=? WHERE tenant_id=? AND branch_id=? AND id=?
            """,status.name(),actor.userId(),note,actor.tenantId(),h.branch(),h.id());
    }
    private AuthenticatedUser staff(){return sessions.requireRoles(ROLE_OWNER,ROLE_BRANCH_MANAGER,ROLE_INVENTORY_CLERK);}
    private AuthenticatedUser reviewer(){return sessions.requireRoles(ROLE_OWNER,ROLE_BRANCH_MANAGER);}
    private ProductEntity product(UUID tenant,UUID product){
        return products.findByIdAndTenantId(product,tenant).filter(ProductEntity::isActive)
            .orElseThrow(()->BusinessException.notFound("PRODUCT_NOT_FOUND","منتج غير موجود أو غير نشط"));
    }
    private Head header(AuthenticatedUser actor,UUID id,boolean write){
        var h=db.query("SELECT * FROM stock_cycle_counts WHERE tenant_id=? AND id=?"+(write?" FOR UPDATE":""),this::head,actor.tenantId(),id)
            .stream().findFirst().orElseThrow(()->BusinessException.notFound("STOCK_COUNT_NOT_FOUND","عملية الجرد غير موجودة"));
        branches.requireBranchAccess(actor,h.branch(),write);
        return h;
    }
    private Head head(ResultSet r,int i)throws SQLException {
        return new Head(r.getObject("id",UUID.class),r.getObject("branch_id",UUID.class),r.getObject("count_date",LocalDate.class),
            Status.valueOf(r.getString("status")),r.getObject("created_at",OffsetDateTime.class),r.getObject("created_by",UUID.class),
            r.getObject("submitted_at",OffsetDateTime.class),r.getObject("submitted_by",UUID.class),
            r.getObject("reviewed_at",OffsetDateTime.class),r.getObject("reviewed_by",UUID.class),r.getString("review_note"));
    }
    private List<StoredLine> lines(UUID tenant,Head h) {
        return db.query("""
            SELECT * FROM stock_cycle_count_lines WHERE tenant_id=? AND branch_id=? AND count_id=? ORDER BY product_id
            """,(r,i)->{
                BigDecimal expected=r.getBigDecimal("expected_quantity"),actual=r.getBigDecimal("actual_quantity");
                return new StoredLine(new Line(r.getObject("product_id",UUID.class),r.getString("product_name"),expected,actual,
                    actual==null?null:actual.subtract(expected),r.getString("reason"),r.getObject("movement_id",UUID.class)),
                    r.getLong("expected_movement_count"));
            },tenant,h.branch(),h.id());
    }
    private Count view(UUID tenant,Head h){
        return new Count(h.id(),h.branch(),h.date(),h.status(),h.created(),h.creator(),h.submitted(),h.submitter(),
            h.reviewed(),h.reviewer(),h.reviewNote(),lines(tenant,h).stream().map(StoredLine::line).toList());
    }
    private static BusinessException badLines(){return BusinessException.badRequest("STOCK_COUNT_LINES_MISMATCH","أدخل كمية فعلية واحدة لكل منتج في الجرد");}
    private static BusinessException wrongState(){return BusinessException.conflict("STOCK_COUNT_STATE","حالة الجرد لا تسمح بهذا الإجراء");}
    private static String trim(String value){return value==null||value.isBlank()?null:value.strip();}
    private record Head(UUID id,UUID branch,LocalDate date,Status status,OffsetDateTime created,UUID creator,
                        OffsetDateTime submitted,UUID submitter,OffsetDateTime reviewed,UUID reviewer,String reviewNote){}
    private record Snapshot(UUID productId,String name,BigDecimal quantity,long movements){}
    private record StoredLine(Line line,long expectedMovementCount){}
    private record Locked(Line line,ProductEntity product,BigDecimal wac){}
}
