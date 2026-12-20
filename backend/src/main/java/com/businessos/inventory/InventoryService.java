package com.businessos.inventory;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.branch.BranchEntity;
import com.businessos.branch.BranchRepository;
import com.businessos.catalog.ProductEntity;
import com.businessos.catalog.ProductRepository;
import com.businessos.common.BusinessException;
import com.businessos.common.IdempotencyService;
import com.businessos.common.PageResponse;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import com.businessos.identity.TenantRole;
import com.businessos.inventory.InventoryDtos.*;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Service
public class InventoryService {

    private final StockBalanceRepository stockBalanceRepository;
    private final StockMovementRepository stockMovementRepository;
    private final InventoryLedgerEngine ledgerEngine;
    private final BranchAuthorizationService branchAuthorizationService;
    private final BranchRepository branchRepository;
    private final ProductRepository productRepository;
    private final SessionContext sessionContext;
    private final IdempotencyService idempotencyService;

    public InventoryService(StockBalanceRepository stockBalanceRepository,
                            StockMovementRepository stockMovementRepository,
                            InventoryLedgerEngine ledgerEngine,
                            BranchAuthorizationService branchAuthorizationService,
                            BranchRepository branchRepository,
                            ProductRepository productRepository,
                            SessionContext sessionContext,
                            IdempotencyService idempotencyService) {
        this.stockBalanceRepository = stockBalanceRepository;
        this.stockMovementRepository = stockMovementRepository;
        this.ledgerEngine = ledgerEngine;
        this.branchAuthorizationService = branchAuthorizationService;
        this.branchRepository = branchRepository;
        this.productRepository = productRepository;
        this.sessionContext = sessionContext;
        this.idempotencyService = idempotencyService;
    }

    @Transactional(readOnly = true)
    public List<StockBalanceResponse> listBalances(UUID branchId, boolean lowStockOnly, String query) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        UUID tenantId = session.tenantId();

        List<UUID> branchIds;
        if (branchId != null) {
            branchAuthorizationService.requireBranchAccess(session, branchId, false);
            branchIds = List.of(branchId);
        } else {
            branchIds = branchAuthorizationService.getAccessibleActiveBranchIds(session);
        }

        if (branchIds.isEmpty()) {
            return List.of();
        }

        Map<UUID, BranchEntity> branches = loadBranchMap(tenantId);
        Map<UUID, ProductEntity> products = loadProductMap(tenantId);
        String needle = (query != null && !query.isBlank()) ? query.trim().toLowerCase(Locale.ROOT) : null;

        return stockBalanceRepository.findAllByTenantIdAndBranchIdIn(tenantId, branchIds).stream()
                .map(sb -> toBalanceResponse(sb, branches.get(sb.getBranchId()), products.get(sb.getProductId())))
                .filter(Objects::nonNull)
                .filter(b -> !lowStockOnly || b.lowStock())
                .filter(b -> needle == null
                        || b.productNameAr().toLowerCase(Locale.ROOT).contains(needle)
                        || b.sku().toLowerCase(Locale.ROOT).contains(needle)
                        || (b.barcode() != null && b.barcode().toLowerCase(Locale.ROOT).contains(needle)))
                .sorted(Comparator.comparing(StockBalanceResponse::branchNameAr)
                        .thenComparing(StockBalanceResponse::productNameAr))
                .toList();
    }

    @Transactional(readOnly = true)
    public PageResponse<StockMovementResponse> listMovements(UUID branchId,
                                                             UUID productId,
                                                             StockMovementType movementType,
                                                             int page,
                                                             int size) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        UUID tenantId = session.tenantId();

        List<UUID> allowedBranches;
        if (branchId != null) {
            branchAuthorizationService.requireBranchAccess(session, branchId, false);
            allowedBranches = List.of(branchId);
        } else {
            allowedBranches = branchAuthorizationService.getAccessibleActiveBranchIds(session);
        }
        if (allowedBranches.isEmpty()) {
            return new PageResponse<>(List.of(), 0, size, 0, 0);
        }

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);

        Specification<StockMovementEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));
            predicates.add(root.get("branchId").in(allowedBranches));
            if (productId != null) {
                predicates.add(cb.equal(root.get("productId"), productId));
            }
            if (movementType != null) {
                predicates.add(cb.equal(root.get("movementType"), movementType));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<StockMovementEntity> pageData = stockMovementRepository.findAll(
                spec, PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt")));

        Map<UUID, BranchEntity> branches = loadBranchMap(tenantId);
        Map<UUID, ProductEntity> products = loadProductMap(tenantId);

        return PageResponse.from(pageData, m -> toMovementResponse(m, branches.get(m.getBranchId()), products.get(m.getProductId())));
    }

    @Transactional
    public StockMovementResponse recordManualReceipt(StockReceiptRequest request, String idempotencyKey) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        branchAuthorizationService.requireActiveBranchAccess(session, request.branchId());

        return idempotencyService.execute(
                session.tenantId(), "STOCK_RECEIPT", idempotencyKey, request,
                () -> {
                    ProductEntity product = ledgerEngine.requireActiveProductAndValidateQty(
                            session.tenantId(), request.productId(), request.quantity());
                    StockMovementEntity movement = ledgerEngine.recordIncoming(
                            session.tenantId(), request.branchId(), request.productId(),
                            StockMovementType.RECEIPT, request.quantity(), request.unitCost(),
                            session.userId(), "MANUAL", null, trimOrNull(request.notes()));
                    BranchEntity branch = branchRepository.findByIdAndTenantId(request.branchId(), session.tenantId()).orElse(null);
                    return toMovementResponse(movement, branch, product);
                },
                StockMovementResponse.class);
    }

    @Transactional
    public StockMovementResponse recordManualIssue(StockIssueRequest request, String idempotencyKey) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        branchAuthorizationService.requireActiveBranchAccess(session, request.branchId());

        return idempotencyService.execute(
                session.tenantId(), "STOCK_ISSUE", idempotencyKey, request,
                () -> {
                    ProductEntity product = ledgerEngine.requireActiveProductAndValidateQty(
                            session.tenantId(), request.productId(), request.quantity());
                    StockMovementType type = request.spoilage() ? StockMovementType.SPOILAGE : StockMovementType.ISSUE;
                    StockMovementEntity movement = ledgerEngine.recordOutgoing(
                            session.tenantId(), request.branchId(), request.productId(),
                            type, request.quantity(),
                            session.userId(), "MANUAL", null, trimOrNull(request.notes()));
                    BranchEntity branch = branchRepository.findByIdAndTenantId(request.branchId(), session.tenantId()).orElse(null);
                    return toMovementResponse(movement, branch, product);
                },
                StockMovementResponse.class);
    }

    @Transactional
    public StockMovementResponse adjustStock(StockAdjustmentRequest request, String idempotencyKey) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER);
        branchAuthorizationService.requireActiveBranchAccess(session, request.branchId());

        return idempotencyService.execute(
                session.tenantId(), "STOCK_ADJUSTMENT", idempotencyKey, request,
                () -> {
                    ProductEntity product = productRepository.findByIdAndTenantId(request.productId(), session.tenantId())
                            .filter(ProductEntity::isActive)
                            .orElseThrow(() -> BusinessException.notFound("PRODUCT_NOT_FOUND", "المنتج غير موجود"));
                    ledgerEngine.validateQuantityPrecision(product, request.countedQuantity(), true);

                    StockBalanceEntity current = ledgerEngine.lockOrCreateBalance(
                            session.tenantId(), request.branchId(), request.productId());
                    BigDecimal diff = request.countedQuantity().subtract(current.getQuantityOnHand())
                            .setScale(4, RoundingMode.HALF_UP);

                    if (diff.compareTo(BigDecimal.ZERO) == 0) {
                        throw BusinessException.badRequest("NO_ADJUSTMENT_NEEDED", "الكمية الفعلية مطابقة للرصيد الحالي بالفعل");
                    }

                    StockMovementEntity movement;
                    if (diff.compareTo(BigDecimal.ZERO) > 0) {
                        BigDecimal unitCost = request.unitCostIfIncrease() != null
                                ? request.unitCostIfIncrease()
                                : (current.getWeightedAvgCost().compareTo(BigDecimal.ZERO) > 0
                                        ? current.getWeightedAvgCost()
                                        : product.getDefaultCostPrice());
                        movement = ledgerEngine.recordIncoming(
                                session.tenantId(), request.branchId(), request.productId(),
                                StockMovementType.ADJUSTMENT_IN, diff, unitCost,
                                session.userId(), "MANUAL_ADJUSTMENT", null, trimOrNull(request.notes()));
                    } else {
                        movement = ledgerEngine.recordOutgoing(
                                session.tenantId(), request.branchId(), request.productId(),
                                StockMovementType.ADJUSTMENT_OUT, diff.abs(),
                                session.userId(), "MANUAL_ADJUSTMENT", null, trimOrNull(request.notes()));
                    }
                    BranchEntity branch = branchRepository.findByIdAndTenantId(request.branchId(), session.tenantId()).orElse(null);
                    return toMovementResponse(movement, branch, product);
                },
                StockMovementResponse.class);
    }

    @Transactional
    public TransferResultResponse transferStock(StockTransferRequest request, String idempotencyKey) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        if (request.fromBranchId().equals(request.toBranchId())) {
            throw BusinessException.badRequest("SAME_BRANCH_TRANSFER", "لا يمكن التحويل من الفرع إلى نفسه");
        }
        BranchEntity fromBranch = branchAuthorizationService.requireActiveBranchAccess(session, request.fromBranchId());
        BranchEntity toBranch = branchAuthorizationService.requireActiveBranchAccess(session, request.toBranchId());

        return idempotencyService.execute(
                session.tenantId(), "STOCK_TRANSFER", idempotencyKey, request,
                () -> {
                    ProductEntity product = ledgerEngine.requireActiveProductAndValidateQty(
                            session.tenantId(), request.productId(), request.quantity());

                    // Acquire row locks in consistent UUID order to prevent deadlocks on opposing transfers
                    if (request.fromBranchId().compareTo(request.toBranchId()) < 0) {
                        ledgerEngine.lockOrCreateBalance(session.tenantId(), request.fromBranchId(), request.productId());
                        ledgerEngine.lockOrCreateBalance(session.tenantId(), request.toBranchId(), request.productId());
                    } else {
                        ledgerEngine.lockOrCreateBalance(session.tenantId(), request.toBranchId(), request.productId());
                        ledgerEngine.lockOrCreateBalance(session.tenantId(), request.fromBranchId(), request.productId());
                    }

                    UUID transferId = UUID.randomUUID();
                    StockMovementEntity outMove = ledgerEngine.recordOutgoing(
                            session.tenantId(), request.fromBranchId(), request.productId(),
                            StockMovementType.TRANSFER_OUT, request.quantity(),
                            session.userId(), "TRANSFER", transferId, trimOrNull(request.notes()));

                    StockMovementEntity inMove = ledgerEngine.recordIncoming(
                            session.tenantId(), request.toBranchId(), request.productId(),
                            StockMovementType.TRANSFER_IN, request.quantity(), outMove.getUnitCost(),
                            session.userId(), "TRANSFER", transferId, trimOrNull(request.notes()));

                    return new TransferResultResponse(
                            transferId,
                            toMovementResponse(outMove, fromBranch, product),
                            toMovementResponse(inMove, toBranch, product));
                },
                TransferResultResponse.class);
    }

    private Map<UUID, BranchEntity> loadBranchMap(UUID tenantId) {
        Map<UUID, BranchEntity> map = new HashMap<>();
        for (BranchEntity b : branchRepository.findAllByTenantIdOrderByMainBranchDescCreatedAtAsc(tenantId)) {
            map.put(b.getId(), b);
        }
        return map;
    }

    private Map<UUID, ProductEntity> loadProductMap(UUID tenantId) {
        Map<UUID, ProductEntity> map = new HashMap<>();
        for (ProductEntity p : productRepository.findAll((r, cq, cb) -> cb.equal(r.get("tenantId"), tenantId))) {
            map.put(p.getId(), p);
        }
        return map;
    }

    private StockBalanceResponse toBalanceResponse(StockBalanceEntity sb, BranchEntity branch, ProductEntity product) {
        if (branch == null || product == null) {
            return null;
        }
        BigDecimal totalValue = sb.getQuantityOnHand().multiply(sb.getWeightedAvgCost()).setScale(4, RoundingMode.HALF_UP);
        boolean lowStock = sb.getQuantityOnHand().compareTo(product.getMinStockThreshold()) <= 0
                && product.getMinStockThreshold().compareTo(BigDecimal.ZERO) > 0;
        return new StockBalanceResponse(
                sb.getBranchId(),
                branch.getNameAr(),
                sb.getProductId(),
                product.getSku(),
                product.getBarcode(),
                product.getNameAr(),
                product.getUnitOfMeasure(),
                sb.getQuantityOnHand(),
                sb.getWeightedAvgCost(),
                totalValue,
                product.getMinStockThreshold(),
                lowStock,
                sb.getUpdatedAt()
        );
    }

    private StockMovementResponse toMovementResponse(StockMovementEntity m, BranchEntity branch, ProductEntity product) {
        return new StockMovementResponse(
                m.getId(),
                m.getBranchId(),
                branch != null ? branch.getNameAr() : "",
                m.getProductId(),
                product != null ? product.getSku() : "",
                product != null ? product.getNameAr() : "",
                m.getMovementType(),
                m.getQuantityDelta(),
                m.getUnitCost(),
                m.getTotalCost(),
                m.getBalanceAfter(),
                m.getWacAfter(),
                m.getReferenceType(),
                m.getReferenceId(),
                m.getNotes(),
                m.getCreatedAt()
        );
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
