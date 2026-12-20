package com.businessos.inventory;

import com.businessos.catalog.ProductEntity;
import com.businessos.catalog.ProductRepository;
import com.businessos.common.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;

/**
 * Core deterministic inventory & Moving Weighted Average Cost (WAC) engine.
 *
 * <p>All stock mutations across manual receipts/issues/adjustments, transfers,
 * purchases, and POS sales MUST flow through this engine inside an active
 * tenant-bound transaction so {@code stock_balances} and append-only
 * {@code stock_movements} remain strictly consistent under concurrency.
 */
@Service
public class InventoryLedgerEngine {

    private final StockBalanceRepository stockBalanceRepository;
    private final StockMovementRepository stockMovementRepository;
    private final ProductRepository productRepository;
    private final JdbcTemplate jdbcTemplate;

    public InventoryLedgerEngine(StockBalanceRepository stockBalanceRepository,
                                 StockMovementRepository stockMovementRepository,
                                 ProductRepository productRepository,
                                 JdbcTemplate jdbcTemplate) {
        this.stockBalanceRepository = stockBalanceRepository;
        this.stockMovementRepository = stockMovementRepository;
        this.productRepository = productRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    public ProductEntity requireActiveProductAndValidateQty(UUID tenantId, UUID productId, BigDecimal qty) {
        ProductEntity product = productRepository.findByIdAndTenantId(productId, tenantId)
                .filter(ProductEntity::isActive)
                .orElseThrow(() -> BusinessException.notFound("PRODUCT_NOT_FOUND", "المنتج غير موجود أو غير نشط"));
        validateQuantityPrecision(product, qty, false);
        return product;
    }

    public void validateQuantityPrecision(ProductEntity product, BigDecimal qty, boolean allowZero) {
        if (qty == null || (!allowZero && qty.compareTo(BigDecimal.ZERO) <= 0) || (allowZero && qty.compareTo(BigDecimal.ZERO) < 0)) {
            throw BusinessException.badRequest("INVALID_QUANTITY", "الكمية المدخلة غير صالحة");
        }
        if (!product.isAllowDecimalQty() && qty.stripTrailingZeros().scale() > 0) {
            throw BusinessException.badRequest(
                    "DECIMAL_QUANTITY_NOT_ALLOWED",
                    "المنتج (" + product.getNameAr() + ") لا يقبل كميات عشرية");
        }
    }

    public StockBalanceEntity lockOrCreateBalance(UUID tenantId, UUID branchId, UUID productId) {
        jdbcTemplate.update(
                "INSERT INTO stock_balances (tenant_id, branch_id, product_id, quantity_on_hand, weighted_avg_cost) " +
                "VALUES (?, ?, ?, 0, 0) " +
                "ON CONFLICT (tenant_id, branch_id, product_id) DO NOTHING",
                tenantId, branchId, productId);

        return stockBalanceRepository.findLocked(tenantId, branchId, productId)
                .orElseThrow(() -> new IllegalStateException("Failed to acquire stock balance row lock"));
    }

    public StockMovementEntity recordIncoming(UUID tenantId,
                                              UUID branchId,
                                              UUID productId,
                                              StockMovementType type,
                                              BigDecimal qty,
                                              BigDecimal incomingUnitCost,
                                              UUID userId,
                                              String referenceType,
                                              UUID referenceId,
                                              String notes) {
        if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.badRequest("INVALID_QUANTITY", "الكمية يجب أن تكون أكبر من صفر");
        }
        if (incomingUnitCost == null || incomingUnitCost.compareTo(BigDecimal.ZERO) < 0) {
            throw BusinessException.badRequest("INVALID_UNIT_COST", "تكلفة الوحدة غير صالحة");
        }

        BigDecimal normalizedQty = qty.setScale(4, RoundingMode.HALF_UP);
        BigDecimal normalizedUnitCost = incomingUnitCost.setScale(4, RoundingMode.HALF_UP);

        StockBalanceEntity balance = lockOrCreateBalance(tenantId, branchId, productId);
        BigDecimal oldQty = balance.getQuantityOnHand();
        BigDecimal oldWac = balance.getWeightedAvgCost();

        BigDecimal newQty = oldQty.add(normalizedQty).setScale(4, RoundingMode.HALF_UP);
        BigDecimal existingValue = oldQty.multiply(oldWac);
        BigDecimal incomingValue = normalizedQty.multiply(normalizedUnitCost);
        BigDecimal newWac = existingValue.add(incomingValue).divide(newQty, 4, RoundingMode.HALF_UP);

        balance.setQuantityOnHand(newQty);
        balance.setWeightedAvgCost(newWac);
        stockBalanceRepository.saveAndFlush(balance);

        StockMovementEntity movement = new StockMovementEntity();
        movement.setTenantId(tenantId);
        movement.setBranchId(branchId);
        movement.setProductId(productId);
        movement.setMovementType(type);
        movement.setQuantityDelta(normalizedQty);
        movement.setUnitCost(normalizedUnitCost);
        movement.setTotalCost(incomingValue.setScale(4, RoundingMode.HALF_UP));
        movement.setBalanceAfter(newQty);
        movement.setWacAfter(newWac);
        movement.setReferenceType(referenceType);
        movement.setReferenceId(referenceId);
        movement.setNotes(notes);
        movement.setCreatedBy(userId);
        return stockMovementRepository.saveAndFlush(movement);
    }

    public StockMovementEntity recordOutgoing(UUID tenantId,
                                              UUID branchId,
                                              UUID productId,
                                              StockMovementType type,
                                              BigDecimal qty,
                                              UUID userId,
                                              String referenceType,
                                              UUID referenceId,
                                              String notes) {
        if (qty == null || qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.badRequest("INVALID_QUANTITY", "الكمية يجب أن تكون أكبر من صفر");
        }

        BigDecimal normalizedQty = qty.setScale(4, RoundingMode.HALF_UP);
        StockBalanceEntity balance = lockOrCreateBalance(tenantId, branchId, productId);
        BigDecimal oldQty = balance.getQuantityOnHand();

        if (oldQty.compareTo(normalizedQty) < 0) {
            throw BusinessException.conflict(
                    "INSUFFICIENT_STOCK",
                    "الرصيد المتاح غير كافٍ لإتمام العملية (المتاح: " + oldQty.stripTrailingZeros().toPlainString() + ")");
        }

        BigDecimal currentWac = balance.getWeightedAvgCost().setScale(4, RoundingMode.HALF_UP);
        BigDecimal newQty = oldQty.subtract(normalizedQty).setScale(4, RoundingMode.HALF_UP);

        balance.setQuantityOnHand(newQty);
        stockBalanceRepository.saveAndFlush(balance);

        BigDecimal movementTotalCost = normalizedQty.negate().multiply(currentWac).setScale(4, RoundingMode.HALF_UP);

        StockMovementEntity movement = new StockMovementEntity();
        movement.setTenantId(tenantId);
        movement.setBranchId(branchId);
        movement.setProductId(productId);
        movement.setMovementType(type);
        movement.setQuantityDelta(normalizedQty.negate());
        movement.setUnitCost(currentWac);
        movement.setTotalCost(movementTotalCost);
        movement.setBalanceAfter(newQty);
        movement.setWacAfter(currentWac);
        movement.setReferenceType(referenceType);
        movement.setReferenceId(referenceId);
        movement.setNotes(notes);
        movement.setCreatedBy(userId);
        return stockMovementRepository.saveAndFlush(movement);
    }

    /**
     * Reverses an earlier purchase receipt safely, deducting the received stock
     * and recomputing remaining branch WAC deterministically.
     */
    public StockMovementEntity recordPurchaseReversalOut(UUID tenantId,
                                                         UUID branchId,
                                                         UUID productId,
                                                         BigDecimal qty,
                                                         BigDecimal originalUnitCost,
                                                         UUID userId,
                                                         UUID purchaseId,
                                                         String notes) {
        BigDecimal normalizedQty = qty.setScale(4, RoundingMode.HALF_UP);
        BigDecimal normalizedOrigCost = originalUnitCost.setScale(4, RoundingMode.HALF_UP);

        StockBalanceEntity balance = lockOrCreateBalance(tenantId, branchId, productId);
        BigDecimal oldQty = balance.getQuantityOnHand();
        if (oldQty.compareTo(normalizedQty) < 0) {
            throw BusinessException.conflict(
                    "INSUFFICIENT_STOCK_FOR_REVERSAL",
                    "لا يمكن إلغاء فاتورة الشراء لأن جزءاً من الكمية تم بيعه أو سحبه بالفعل");
        }

        BigDecimal newQty = oldQty.subtract(normalizedQty).setScale(4, RoundingMode.HALF_UP);
        BigDecimal reversedValue = normalizedQty.multiply(normalizedOrigCost);
        BigDecimal newWac;
        if (newQty.compareTo(BigDecimal.ZERO) == 0) {
            newWac = BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        } else {
            BigDecimal remainingValue = oldQty.multiply(balance.getWeightedAvgCost()).subtract(reversedValue);
            if (remainingValue.compareTo(BigDecimal.ZERO) < 0) {
                remainingValue = BigDecimal.ZERO;
            }
            newWac = remainingValue.divide(newQty, 4, RoundingMode.HALF_UP);
        }

        balance.setQuantityOnHand(newQty);
        balance.setWeightedAvgCost(newWac);
        stockBalanceRepository.saveAndFlush(balance);

        StockMovementEntity movement = new StockMovementEntity();
        movement.setTenantId(tenantId);
        movement.setBranchId(branchId);
        movement.setProductId(productId);
        movement.setMovementType(StockMovementType.PURCHASE_RETURN);
        movement.setQuantityDelta(normalizedQty.negate());
        movement.setUnitCost(normalizedOrigCost);
        movement.setTotalCost(reversedValue.negate().setScale(4, RoundingMode.HALF_UP));
        movement.setBalanceAfter(newQty);
        movement.setWacAfter(newWac);
        movement.setReferenceType("PURCHASE_REVERSAL");
        movement.setReferenceId(purchaseId);
        movement.setNotes(notes);
        movement.setCreatedBy(userId);
        return stockMovementRepository.saveAndFlush(movement);
    }
}
