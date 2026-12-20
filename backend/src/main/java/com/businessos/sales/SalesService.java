package com.businessos.sales;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.catalog.ProductEntity;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import com.businessos.identity.TenantRole;
import com.businessos.inventory.InventoryLedgerEngine;
import com.businessos.inventory.StockMovementType;
import com.businessos.sales.SalesDtos.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

import static com.businessos.identity.TenantRole.*;

@Service
public class SalesService {
    private final JdbcTemplate db;
    private final SessionContext sessions;
    private final BranchAuthorizationService branches;
    private final InventoryLedgerEngine ledger;
    private final IdempotencyService idempotency;
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(4);
    private static final String SELECT_SALE = """
            SELECT s.*, c.name_ar AS customer_name FROM wholesale_sales s
            JOIN wholesale_customers c ON c.tenant_id=s.tenant_id AND c.id=s.customer_id
            """;
    private static final String SELECT_LINE = """
            SELECT * FROM wholesale_sale_lines WHERE tenant_id=? AND sale_id=? ORDER BY position
            """;

    public SalesService(JdbcTemplate db, SessionContext sessions, BranchAuthorizationService branches,
                        InventoryLedgerEngine ledger, IdempotencyService idempotency) {
        this.db = db;
        this.sessions = sessions;
        this.branches = branches;
        this.ledger = ledger;
        this.idempotency = idempotency;
    }

    @Transactional(readOnly = true)
    public List<Customer> customers(String query) {
        var session = session();
        String term = trimmed(query);
        if (term != null && term.length() > 120)
            throw BusinessException.badRequest("QUERY_TOO_LONG", "نص البحث طويل");
        if (term == null) return db.query("""
                SELECT id,name_ar,name_en,phone FROM wholesale_customers
                WHERE tenant_id=? AND is_active ORDER BY name_ar,id LIMIT 100
                """, SalesService::customer, session.tenantId());
        String like = "%" + term.replace("!", "!!").replace("%","!%").replace("_","!_") + "%";
        return db.query("""
                SELECT id,name_ar,name_en,phone FROM wholesale_customers WHERE tenant_id=? AND is_active
                AND (name_ar ILIKE ? ESCAPE '!' OR name_en ILIKE ? ESCAPE '!' OR phone ILIKE ? ESCAPE '!')
                ORDER BY name_ar,id LIMIT 100
                """, SalesService::customer, session.tenantId(), like, like, like);
    }

    @Transactional
    public Customer createCustomer(CreateCustomer request) {
        var session = sessions.requireRoles(ROLE_OWNER, ROLE_BRANCH_MANAGER);
        var id = UUID.randomUUID();
        String name = request.nameAr().trim();
        String english = trimmed(request.nameEn());
        String phone = trimmed(request.phone());
        db.update("INSERT INTO wholesale_customers (id,tenant_id,name_ar,name_en,phone) VALUES (?,?,?,?,?)",
                id,session.tenantId(),name,english,phone);
        return new Customer(id,name,english,phone);
    }

    @Transactional(readOnly = true)
    public Packaging packaging(UUID productId) {
        UUID tenant = session().tenantId();
        ledger.requireActiveProductAndValidateQty(tenant, productId, BigDecimal.ONE);
        return new Packaging(productId, cartonSize(tenant, productId));
    }

    @Transactional
    public Packaging setPackaging(UUID productId, SetPackaging request) {
        UUID tenant = sessions.requireRoles(ROLE_OWNER, ROLE_BRANCH_MANAGER).tenantId();
        ledger.requireActiveProductAndValidateQty(tenant, productId, BigDecimal.ONE);
        db.update("""
                INSERT INTO wholesale_packaging (tenant_id,product_id,units_per_carton) VALUES (?,?,?)
                ON CONFLICT (tenant_id,product_id) DO UPDATE SET units_per_carton=EXCLUDED.units_per_carton
                """, tenant, productId, request.unitsPerCarton());
        return new Packaging(productId, request.unitsPerCarton());
    }

    @Transactional(readOnly = true)
    public CustomerPrice customerPrice(UUID customerId, UUID productId) {
        UUID tenant = session().tenantId();
        requireCustomer(tenant,customerId);
        var product = ledger.requireActiveProductAndValidateQty(tenant,productId,BigDecimal.ONE);
        return currentPrice(tenant,customerId,product);
    }

    @Transactional
    public CustomerPrice setCustomerPrice(UUID customerId, UUID productId, SetCustomerPrice request) {
        UUID tenant = sessions.requireRoles(ROLE_OWNER, ROLE_BRANCH_MANAGER).tenantId();
        requireCustomer(tenant,customerId);
        ledger.requireActiveProductAndValidateQty(tenant,productId,BigDecimal.ONE);
        db.update("""
                INSERT INTO wholesale_customer_prices (tenant_id,customer_id,product_id,unit_price) VALUES (?,?,?,?)
                ON CONFLICT (tenant_id,customer_id,product_id) DO UPDATE SET unit_price=EXCLUDED.unit_price
                """,tenant,customerId,productId,request.unitPrice());
        return new CustomerPrice(customerId,productId,scaled(request.unitPrice()),true);
    }

    @Transactional(readOnly = true)
    public Credit credit(UUID customer, UUID branch) {
        var session = session();
        branches.requireBranchAccess(session,branch,false);
        requireCustomer(session.tenantId(),customer);
        return creditSnapshot(session.tenantId(),branch,customer);
    }

    @Transactional
    public Credit setCredit(UUID customer, UUID branch, SetCreditLimit request) {
        var session = sessions.requireRoles(ROLE_OWNER);
        UUID tenant = session.tenantId();
        branches.requireActiveBranchAccess(session,branch);
        requireCustomer(tenant,customer);
        lockCredit(tenant,branch,customer);
        db.update("""
                INSERT INTO wholesale_credit_limits (tenant_id,branch_id,customer_id,credit_limit,updated_by) VALUES (?,?,?,?,?)
                ON CONFLICT (tenant_id,branch_id,customer_id)
                   DO UPDATE SET credit_limit=EXCLUDED.credit_limit,updated_by=EXCLUDED.updated_by,updated_at=NOW()
                """,tenant,branch,customer,request.creditLimit(),session.userId());
        return creditSnapshot(tenant,branch,customer);
    }

    // A customer may have no limit row yet. Lock the business key on all exposure-increasing
    // paths, so a new sale can't slip between the owner setting a limit and reading exposure.
    private void lockCredit(UUID tenant, UUID branch, UUID customer) {
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))",Object.class,
                "wholesale-credit:" + tenant + ":" + branch + ":" + customer);
    }

    private Credit creditSnapshot(UUID tenant, UUID branch, UUID customer) {
        return db.queryForObject("""
                SELECT (SELECT credit_limit FROM wholesale_credit_limits WHERE tenant_id=? AND branch_id=? AND customer_id=?) AS credit_limit,
                       COALESCE((SELECT SUM(ordered_amount-paid_amount-returned_amount) FROM wholesale_sales
                                 WHERE tenant_id=? AND branch_id=? AND customer_id=?),0) +
                       COALESCE((SELECT SUM(amount-paid_amount) FROM opening_receivables
                                 WHERE tenant_id=? AND branch_id=? AND customer_id=?),0) AS exposure
                """,(rs,n) -> new Credit(customer,branch,rs.getBigDecimal("credit_limit"),rs.getBigDecimal("exposure")),
                tenant,branch,customer,tenant,branch,customer,tenant,branch,customer);
    }

    private Integer cartonSize(UUID tenant, UUID product) {
        return db.query("SELECT units_per_carton FROM wholesale_packaging WHERE tenant_id=? AND product_id=?",
                (rs,n) -> rs.getInt(1),tenant,product).stream().findFirst().orElse(null);
    }

    private CustomerPrice currentPrice(UUID tenant, UUID customer, ProductEntity product) {
        return db.query("""
                SELECT unit_price FROM wholesale_customer_prices WHERE tenant_id=? AND customer_id=? AND product_id=?
                """,(rs,n) -> new CustomerPrice(customer,product.getId(),rs.getBigDecimal(1),true),tenant,customer,product.getId())
                .stream().findFirst().orElseGet(() -> new CustomerPrice(customer,product.getId(),product.getSellingPrice(),false));
    }

    private void requireCustomer(UUID tenant, UUID customer) {
        if (db.query("SELECT id FROM wholesale_customers WHERE tenant_id=? AND id=? AND is_active",
                (rs,n) -> rs.getObject(1,UUID.class),tenant,customer).isEmpty())
            throw BusinessException.notFound("CUSTOMER_NOT_FOUND","العميل غير موجود أو غير نشط");
    }

    @Transactional(readOnly = true)
    public List<Sale> sales(UUID branchId) {
        var session = session();
        branches.requireBranchAccess(session, branchId, false);
        return db.query(SELECT_SALE + " WHERE s.tenant_id=? AND s.branch_id=? ORDER BY s.created_at DESC,s.id LIMIT 100",
                        SalesService::sale,session.tenantId(),branchId)
                .stream().map(s -> render(session.tenantId(),s)).toList();
    }

    @Transactional(readOnly = true)
    public Sale get(UUID id) {
        var session = session();
        return render(session.tenantId(), requiredSale(session, id, false));
    }

    @Transactional
    public Sale create(NewSale request, String key) {
        var session = session();
        UUID tenant = session.tenantId();
        UUID branch = request.branchId();
        branches.requireActiveBranchAccess(session, branch);
        return idempotency.execute(tenant, "WHOLESALE_CREATE_" + session.userId(), requiredKey(key), request, () -> {
            requireCustomer(tenant,request.customerId());
            boolean immediate = request.fulfillment() != Fulfillment.DEFERRED;

            Set<UUID> seen = new HashSet<>();
            List<PreparedLine> lines = new ArrayList<>();
            BigDecimal total = ZERO;
            for (NewLine input : request.items()) {
                if (!seen.add(input.productId()))
                    throw BusinessException.badRequest("DUPLICATE_SALE_PRODUCT","ادمج تكرار نفس الصنف في بند واحد");
                SaleUnit unit = input.unit() == null ? SaleUnit.PIECE : input.unit();
                Integer carton = unit == SaleUnit.CARTON ? cartonSize(tenant,input.productId()) : null;
                if (unit == SaleUnit.CARTON && carton == null) {
                    ledger.requireActiveProductAndValidateQty(tenant,input.productId(),BigDecimal.ONE);
                    throw BusinessException.conflict("CARTON_NOT_CONFIGURED","لم يتم تحديد عدد القطع في الكرتونة");
                }
                if (carton != null && input.quantity().stripTrailingZeros().scale() > 0)
                    throw BusinessException.badRequest("FRACTIONAL_CARTON","عدد الكراتين يجب أن يكون عدداً صحيحاً");
                var multiplier = carton == null ? BigDecimal.ONE : BigDecimal.valueOf(carton);
                BigDecimal baseQuantity = scaled(input.quantity().multiply(multiplier));
                if (baseQuantity.precision() > 19)
                    throw BusinessException.badRequest("SALE_QUANTITY_OUT_OF_RANGE","الكمية أكبر من القيمة المسموحة");
                ProductEntity product = ledger.requireActiveProductAndValidateQty(tenant,input.productId(),baseQuantity);
                BigDecimal listed = bounded(currentPrice(tenant,request.customerId(),product).unitPrice().multiply(multiplier));
                BigDecimal price = input.unitPrice() == null ? listed : scaled(input.unitPrice());
                if (session.role()==ROLE_CASHIER && listed.compareTo(price)!=0)
                    throw BusinessException.forbidden("SALE_PRICE_CHANGE_DENIED","تغيير السعر يحتاج موافقة المدير");
                BigDecimal lineTotal = gross(input.quantity(),price,product.getTaxRate(),product.isTaxInclusive());
                total = bounded(total.add(lineTotal));
                lines.add(new PreparedLine(input,product,lineTotal,lines.size(),unit,carton,baseQuantity,price));
            }

            String override = trimmed(request.creditOverrideReason());
            if (override != null && session.role() == ROLE_CASHIER)
                throw BusinessException.forbidden("CREDIT_OVERRIDE_DENIED","تجاوز الحد الائتماني يحتاج صلاحية المدير");
            lockCredit(tenant,branch,request.customerId());
            var credit = creditSnapshot(tenant,branch,request.customerId());
            BigDecimal after = credit.exposure().add(total);
            boolean exceeds = total.signum() > 0 && credit.creditLimit() != null && after.compareTo(credit.creditLimit()) > 0;
            if (exceeds && (override == null || override.length() < 3))
                throw BusinessException.conflict("CREDIT_LIMIT_EXCEEDED","الطلب يتجاوز الحد الائتماني للعميل");

            UUID id = UUID.randomUUID();
            String number = "SAL-" + id.toString().replace("-","").toUpperCase(Locale.ROOT);
            db.update("""
                    INSERT INTO wholesale_sales (id,tenant_id,branch_id,customer_id,document_number,total_amount,ordered_amount,notes,created_by)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """,id,tenant,branch,request.customerId(),number,immediate ? total : ZERO,total,trimmed(request.notes()),session.userId());

            if (exceeds) {
                db.update("""
                        INSERT INTO wholesale_credit_overrides
                            (tenant_id,branch_id,customer_id,sale_id,credit_limit,exposure_before,exposure_after,reason,overridden_by)
                        VALUES (?,?,?,?,?,?,?,?,?)
                        """,tenant,branch,request.customerId(),id,credit.creditLimit(),credit.exposure(),after,override,session.userId());
            }
            lines.sort(Comparator.comparing(l -> l.input().productId()));
            for (PreparedLine line : lines) {
                var input = line.input();
                var product = line.product();
                BigDecimal unitCost = immediate
                        ? ledger.recordOutgoing(tenant,branch,input.productId(),StockMovementType.SALE,line.baseQty(),
                            session.userId(),"WHOLESALE_SALE",id,null).getUnitCost()
                        : ZERO;
                db.update("""
                        INSERT INTO wholesale_sale_lines
                          (id,tenant_id,sale_id,product_id,product_name,position,quantity,unit_price,unit_cost,tax_rate,tax_inclusive,line_total,
                           sale_unit,ordered_units,units_per_carton,delivered_quantity)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """,UUID.randomUUID(),tenant,id,input.productId(),product.getNameAr(),line.position(),
                        line.baseQty(),line.price(),unitCost,product.getTaxRate(),product.isTaxInclusive(),line.total(),
                        line.unit().name(),input.quantity(),line.carton(),immediate ? line.baseQty() : ZERO);
            }
            return render(tenant,requiredSale(session,id,false));
        },Sale.class);
    }

    @Transactional
    public Sale payment(UUID id, NewPayment request, String key) {
        var session=session();
        UUID tenant=session.tenantId();
        // Check access (including branch) before allowing a cached response.
        var sale = requiredSale(session,id,true);
        return idempotency.execute(tenant,"WHOLESALE_PAY_" + session.userId(),requiredKey(key),new KeyPayload(id,request),()->{
            BigDecimal amount = scaled(request.amount());
            if (amount.compareTo(sale.due())>0)
                throw BusinessException.conflict("PAYMENT_EXCEEDS_DUE","المبلغ أكبر من المتبقي على الفاتورة");
            Drawer drawer = request.method()==PaymentMethod.CASH ? lockDrawer(tenant,sale.branchId()) : null;
            UUID paymentId=UUID.randomUUID();
            db.update("""
                    INSERT INTO payments
                     (id,tenant_id,branch_id,cash_account_id,direction,party_type,party_id,payment_method,amount,unallocated_amount,reference_note,created_by)
                    VALUES (?,?,?,?,'INBOUND','CUSTOMER',?,?,?,0,?,?)
                    """,paymentId,tenant,sale.branchId(),drawer==null?null:drawer.id(),sale.customerId(),
                    request.method().name(),amount,trimmed(request.referenceNote()),session.userId());
            db.update("""
                    INSERT INTO payment_allocations (tenant_id,payment_id,target_type,target_id,allocated_amount)
                    VALUES (?,?,'SALE',?,?)
                    """,tenant,paymentId,id,amount);
            if (drawer!=null) {
                BigDecimal after=bounded(drawer.balance().add(amount));
                db.update("UPDATE cash_accounts SET current_balance=?,updated_at=NOW() WHERE tenant_id=? AND branch_id=? AND id=?",
                        after,tenant,sale.branchId(),drawer.id());
                db.update("""
                        INSERT INTO cash_movements (tenant_id,branch_id,cash_account_id,movement_type,amount,signed_amount,balance_after,
                            reference_type,reference_id,notes,created_by)
                        VALUES (?,?,?,'INFLOW',?,?,?,'SALE_PAYMENT',?,?,?)
                        """,tenant,sale.branchId(),drawer.id(),amount,amount,after,paymentId,
                        trimmed(request.referenceNote()),session.userId());
            }
            db.update("UPDATE wholesale_sales SET paid_amount=paid_amount+? WHERE tenant_id=? AND id=?",amount,tenant,id);
            return render(tenant,requiredSale(session,id,false));
        },Sale.class);
    }

    @Transactional
    public Sale deliver(UUID id, NewDelivery request, String key) {
        var session = sessions.requireRoles(ROLE_OWNER,ROLE_BRANCH_MANAGER);
        UUID tenant = session.tenantId();
        var sale = requiredSale(session,id,true);
        return idempotency.execute(tenant,"WHOLESALE_DELIVERY_" + session.userId(),requiredKey(key),new KeyPayload(id,request),()->{
            Map<UUID,StoredLine> original = new HashMap<>();
            for (StoredLine l : lines(tenant,id)) original.put(l.id(),l);
            Set<UUID> seen = new HashSet<>();
            List<PreparedDelivery> deliveries = new ArrayList<>();
            BigDecimal total = ZERO;
            for (DeliveryLine input : request.items()) {
                if (!seen.add(input.lineId()))
                    throw BusinessException.badRequest("DUPLICATE_DELIVERY_LINE","ادمج تكرار نفس البند في سطر واحد");
                StoredLine line = original.get(input.lineId());
                if (line == null) throw BusinessException.notFound("SALE_LINE_NOT_FOUND","بند البيع غير موجود");
                ledger.requireActiveProductAndValidateQty(tenant,line.productId(),input.quantity());
                BigDecimal cumulative = line.delivered().add(input.quantity());
                if (cumulative.compareTo(line.qty()) > 0)
                    throw BusinessException.conflict("DELIVERY_EXCEEDS_ORDER","الكمية أكبر من المتبقي للتسليم");
                BigDecimal amount = prorate(line.total(),cumulative,line.qty()).subtract(prorate(line.total(),line.delivered(),line.qty()));
                total = bounded(total.add(amount));
                deliveries.add(new PreparedDelivery(line,input.quantity(),amount));
            }
            UUID delivery = UUID.randomUUID();
            db.update("INSERT INTO wholesale_deliveries (id,tenant_id,sale_id,confirmed_by) VALUES (?,?,?,?)",
                    delivery,tenant,id,session.userId());
            deliveries.sort(Comparator.comparing(l -> l.line().productId()));
            for (PreparedDelivery d : deliveries) {
                var l = d.line();
                var stock = ledger.recordOutgoing(tenant,sale.branchId(),l.productId(),StockMovementType.SALE,d.quantity(),
                        session.userId(),"WHOLESALE_DELIVERY",delivery,null);
                db.update("""
                        INSERT INTO wholesale_delivery_lines (tenant_id,sale_id,delivery_id,line_id,delivered_before,quantity,unit_cost,amount)
                        VALUES (?,?,?,?,?,?,?,?)
                        """,tenant,id,delivery,l.id(),l.delivered(),d.quantity(),stock.getUnitCost(),d.amount());
                db.update("UPDATE wholesale_sale_lines SET delivered_quantity=delivered_quantity+? WHERE tenant_id=? AND sale_id=? AND id=?",
                        d.quantity(),tenant,id,l.id());
            }
            db.update("UPDATE wholesale_sales SET total_amount=total_amount+? WHERE tenant_id=? AND id=?",total,tenant,id);
            return render(tenant,requiredSale(session,id,false));
        },Sale.class);
    }

    // Assign returns to the earliest confirmed sale quantities first; do not use the latest warehouse cost.
    private BigDecimal returnCost(UUID tenant, UUID sale, StoredLine line, BigDecimal quantity) {
        var batches = db.query("""
                SELECT delivered_before,quantity,unit_cost FROM wholesale_delivery_lines
                WHERE tenant_id=? AND sale_id=? AND line_id=? ORDER BY delivered_before
                """,(rs,n) -> new CostBatch(rs.getBigDecimal(1),rs.getBigDecimal(2),rs.getBigDecimal(3)),tenant,sale,line.id());
        if (batches.isEmpty()) return line.unitCost(); // immediate V11 or immediate current order
        BigDecimal start = line.returned(), end = start.add(quantity);
        BigDecimal allocated = ZERO, value = ZERO;
        for (CostBatch batch : batches) {
            BigDecimal overlap = end.min(batch.offset().add(batch.qty())).subtract(start.max(batch.offset())).max(ZERO);
            allocated = allocated.add(overlap);
            value = value.add(overlap.multiply(batch.unitCost()));
        }
        if (allocated.compareTo(quantity) != 0) throw new IllegalStateException("Incomplete wholesale delivery cost history");
        return value.divide(quantity,4,RoundingMode.HALF_UP);
    }

    @Transactional
    public Sale salesReturn(UUID id, NewReturn request, String key) {
        var session=sessions.requireRoles(ROLE_OWNER,ROLE_BRANCH_MANAGER);
        UUID tenant=session.tenantId();
        var sale=requiredSale(session,id,true);
        return idempotency.execute(tenant,"WHOLESALE_RETURN_" + session.userId(),requiredKey(key),new KeyPayload(id,request),()->{
            Map<UUID,StoredLine> original = new HashMap<>();
            for (StoredLine l : lines(tenant,id)) original.put(l.id(),l);
            Set<UUID> seen = new HashSet<>();
            List<PreparedReturn> returns = new ArrayList<>();
            BigDecimal total = ZERO;
            for (ReturnLine input : request.items()) {
                if (!seen.add(input.lineId()))
                    throw BusinessException.badRequest("DUPLICATE_RETURN_LINE","ادمج تكرار نفس البند في سطر واحد");
                StoredLine l=original.get(input.lineId());
                if (l==null) throw BusinessException.notFound("SALE_LINE_NOT_FOUND","بند البيع غير موجود");
                ledger.requireActiveProductAndValidateQty(tenant,l.productId(),input.quantity());
                BigDecimal cumulative=l.returned().add(input.quantity());
                if (cumulative.compareTo(l.delivered())>0)
                    throw BusinessException.conflict("RETURN_EXCEEDS_SOLD","الكمية المرتجعة أكبر من المتبقي في البيع");
                // Use cumulative proportions of the saved gross: repeated fractional returns
                // cannot accumulate rounding that exceeds the original invoice's exact line value.
                BigDecimal after=prorate(l.total(),cumulative,l.qty());
                BigDecimal before=prorate(l.total(),l.returned(),l.qty());
                BigDecimal credit=after.subtract(before);
                total=bounded(total.add(credit));
                returns.add(new PreparedReturn(l,input.quantity(),credit,returnCost(tenant,id,l,input.quantity())));
            }
            if (total.compareTo(sale.due())>0)
                throw BusinessException.conflict("CASH_REFUND_REQUIRED","المرتجع يتطلب رد مبلغ مدفوع؛ رد المدفوعات غير متاح في هذه العملية");
            UUID returnId=UUID.randomUUID();
            db.update("""
                    INSERT INTO wholesale_sale_returns (id,tenant_id,sale_id,amount,reason,created_by)
                    VALUES (?,?,?,?,?,?)
                    """,returnId,tenant,id,total,request.reason().trim(),session.userId());
            returns.sort(Comparator.comparing(l -> l.line().productId()));
            for (PreparedReturn l : returns) {
                ledger.recordIncoming(tenant,sale.branchId(),l.line().productId(),StockMovementType.SALE_RETURN,
                        l.quantity(),l.unitCost(),session.userId(),"WHOLESALE_RETURN",returnId,null);
                db.update("""
                        INSERT INTO wholesale_sale_return_lines (return_id,line_id,tenant_id,sale_id,quantity,amount)
                        VALUES (?,?,?,?,?,?)
                        """,returnId,l.line().id(),tenant,id,l.quantity(),l.credit());
                db.update("UPDATE wholesale_sale_lines SET returned_quantity=returned_quantity+? WHERE tenant_id=? AND sale_id=? AND id=?",
                        l.quantity(),tenant,id,l.line().id());
            }
            db.update("UPDATE wholesale_sales SET returned_amount=returned_amount+? WHERE tenant_id=? AND id=?",total,tenant,id);
            return render(tenant,requiredSale(session,id,false));
        },Sale.class);
    }

    private Drawer lockDrawer(UUID tenant, UUID branch) {
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))",Object.class,"cash-drawer:" + tenant + ":" + branch);
        db.update("""
                INSERT INTO cash_accounts (tenant_id,branch_id,name_ar,account_type,is_default)
                VALUES (?,?,'الخزنة الرئيسية','CASH_DRAWER',TRUE)
                ON CONFLICT (tenant_id,branch_id) WHERE is_default=TRUE DO NOTHING
                """,tenant,branch);
        return db.query("""
                SELECT id,current_balance FROM cash_accounts WHERE tenant_id=? AND branch_id=? AND is_default
                AND is_active AND account_type='CASH_DRAWER' FOR UPDATE
                """,(rs,n)->new Drawer(rs.getObject("id",UUID.class),rs.getBigDecimal("current_balance")),tenant,branch)
                .stream().findFirst().orElseThrow(()->BusinessException.conflict("CASH_DRAWER_UNAVAILABLE","الخزنة الرئيسية غير متاحة"));
    }

    private StoredSale requiredSale(AuthenticatedUser session, UUID id, boolean write) {
        var tenant = session.tenantId();
        var sale = db.query(SELECT_SALE + " WHERE s.tenant_id=? AND s.id=?",SalesService::sale,tenant,id)
                .stream().findFirst().orElseThrow(SalesService::notFound);
        branches.requireBranchAccess(session,sale.branchId(),write);
        // Lock after branch permission has been checked; re-read paid/returned after lock.
        if (!write) return sale;
        return db.query(SELECT_SALE + " WHERE s.tenant_id=? AND s.id=? FOR UPDATE OF s",SalesService::sale,tenant,id)
                .stream().findFirst().orElseThrow(SalesService::notFound);
    }

    private static BusinessException notFound() {
        return BusinessException.notFound("SALE_NOT_FOUND","البيع غير موجود");
    }

    private Sale render(UUID tenant, StoredSale s) {
        var rows = lines(tenant,s.id());
        DeliveryStatus status = rows.stream().allMatch(l -> l.delivered().compareTo(l.qty()) == 0)
                ? DeliveryStatus.DELIVERED : rows.stream().anyMatch(l -> l.delivered().signum() > 0)
                ? DeliveryStatus.PARTIAL : DeliveryStatus.PENDING;
        return new Sale(s.id(),s.branchId(),s.customerId(),s.customerName(),s.number(),s.total(),s.paid(),s.returned(),s.due(),s.notes(),s.createdAt(),
                rows.stream().map(l -> new Line(l.id(),l.productId(),l.name(),l.qty(),l.unitPrice(),l.total(),l.returned(),
                        l.unit(),l.orderedUnits(),l.carton(),l.delivered())).toList(),s.ordered(),status);
    }

    private List<StoredLine> lines(UUID tenant, UUID saleId) {
        return db.query(SELECT_LINE,(rs,n)->new StoredLine(rs.getObject("id",UUID.class),rs.getObject("product_id",UUID.class),
                rs.getString("product_name"),rs.getBigDecimal("quantity"),rs.getBigDecimal("unit_price"),
                rs.getBigDecimal("unit_cost"),rs.getBigDecimal("line_total"),rs.getBigDecimal("returned_quantity"),
                SaleUnit.valueOf(rs.getString("sale_unit")),rs.getBigDecimal("ordered_units"),rs.getObject("units_per_carton",Integer.class),
                rs.getBigDecimal("delivered_quantity")),tenant,saleId);
    }

    private AuthenticatedUser session() {
        return sessions.requireRoles(TenantRole.ROLE_OWNER,TenantRole.ROLE_BRANCH_MANAGER,TenantRole.ROLE_CASHIER);
    }

    private static StoredSale sale(ResultSet rs,int number) throws SQLException {
        return new StoredSale(rs.getObject("id",UUID.class),rs.getObject("branch_id",UUID.class),rs.getObject("customer_id",UUID.class),
                rs.getString("customer_name"),rs.getString("document_number"),rs.getBigDecimal("total_amount"),rs.getBigDecimal("paid_amount"),
                rs.getBigDecimal("returned_amount"),rs.getBigDecimal("ordered_amount"),rs.getString("notes"),rs.getTimestamp("created_at").toInstant());
    }

    private static Customer customer(ResultSet rs,int number) throws SQLException {
        return new Customer(rs.getObject("id",UUID.class),rs.getString("name_ar"),rs.getString("name_en"),rs.getString("phone"));
    }

    static BigDecimal gross(BigDecimal qty, BigDecimal price, BigDecimal taxRate, boolean inclusive) {
        BigDecimal base=qty.multiply(price);
        return bounded(inclusive ? base : base.multiply(BigDecimal.ONE.add(taxRate.movePointLeft(2))));
    }

    static BigDecimal prorate(BigDecimal total, BigDecimal quantity, BigDecimal initialQuantity) {
        return total.multiply(quantity).divide(initialQuantity,4,RoundingMode.HALF_UP);
    }

    private static BigDecimal bounded(BigDecimal value) {
        BigDecimal normalized=scaled(value);
        if (normalized.precision()>19)
            throw BusinessException.badRequest("SALE_AMOUNT_OUT_OF_RANGE","المبلغ أكبر من القيمة المسموحة");
        return normalized;
    }

    private static BigDecimal scaled(BigDecimal value) { return value.setScale(4,RoundingMode.HALF_UP); }

    private static String requiredKey(String key) {
        if (key==null || key.isBlank())
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED","يرجى إرفاق مفتاح منع تكرار العملية");
        return key;
    }

    private static String trimmed(String input) {
        return input==null || input.isBlank() ? null : input.trim();
    }

    private record StoredSale(UUID id, UUID branchId, UUID customerId, String customerName, String number,
                              BigDecimal total, BigDecimal paid, BigDecimal returned, BigDecimal ordered, String notes, Instant createdAt) {
        BigDecimal due() { return total.subtract(paid).subtract(returned); }
    }

    private record StoredLine(UUID id,UUID productId,String name,BigDecimal qty,BigDecimal unitPrice,BigDecimal unitCost,
                              BigDecimal total,BigDecimal returned,SaleUnit unit,BigDecimal orderedUnits,Integer carton,BigDecimal delivered) {}
    private record PreparedLine(NewLine input,ProductEntity product,BigDecimal total,int position,
                                SaleUnit unit,Integer carton,BigDecimal baseQty,BigDecimal price) {}
    private record PreparedDelivery(StoredLine line,BigDecimal quantity,BigDecimal amount) {}
    private record CostBatch(BigDecimal offset,BigDecimal qty,BigDecimal unitCost) {}
    private record PreparedReturn(StoredLine line,BigDecimal quantity,BigDecimal credit,BigDecimal unitCost) {}
    private record Drawer(UUID id,BigDecimal balance) {}
    private record KeyPayload(UUID saleId,Object request) {}
}
