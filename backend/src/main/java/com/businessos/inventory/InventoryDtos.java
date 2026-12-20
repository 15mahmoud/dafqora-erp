package com.businessos.inventory;

import com.businessos.catalog.UnitOfMeasure;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class InventoryDtos {

    private InventoryDtos() {
    }

    public record StockReceiptRequest(
            @NotNull(message = "الفرع مطلوب")
            UUID branchId,

            @NotNull(message = "المنتج مطلوب")
            UUID productId,

            @NotNull(message = "الكمية مطلوبة")
            @DecimalMin(value = "0.0001", message = "الكمية يجب أن تكون أكبر من صفر")
            BigDecimal quantity,

            @NotNull(message = "تكلفة الوحدة مطلوبة")
            @DecimalMin(value = "0.0000", message = "التكلفة لا يمكن أن تكون سالبة")
            BigDecimal unitCost,

            String notes
    ) {
    }

    public record StockIssueRequest(
            @NotNull(message = "الفرع مطلوب")
            UUID branchId,

            @NotNull(message = "المنتج مطلوب")
            UUID productId,

            @NotNull(message = "الكمية مطلوبة")
            @DecimalMin(value = "0.0001", message = "الكمية يجب أن تكون أكبر من صفر")
            BigDecimal quantity,

            boolean spoilage,

            String notes
    ) {
    }

    public record StockAdjustmentRequest(
            @NotNull(message = "الفرع مطلوب")
            UUID branchId,

            @NotNull(message = "المنتج مطلوب")
            UUID productId,

            @NotNull(message = "الكمية الفعلية الجديدة مطلوبة")
            @DecimalMin(value = "0.0000", message = "الكمية الفعلية لا يمكن أن تكون سالبة")
            BigDecimal countedQuantity,

            BigDecimal unitCostIfIncrease,

            String notes
    ) {
    }

    public record StockTransferRequest(
            @NotNull(message = "الفرع المرسل مطلوب")
            UUID fromBranchId,

            @NotNull(message = "الفرع المستلم مطلوب")
            UUID toBranchId,

            @NotNull(message = "المنتج مطلوب")
            UUID productId,

            @NotNull(message = "الكمية مطلوبة")
            @DecimalMin(value = "0.0001", message = "الكمية يجب أن تكون أكبر من صفر")
            BigDecimal quantity,

            String notes
    ) {
    }

    public record StockBalanceResponse(
            UUID branchId,
            String branchNameAr,
            UUID productId,
            String sku,
            String barcode,
            String productNameAr,
            UnitOfMeasure unitOfMeasure,
            BigDecimal quantityOnHand,
            BigDecimal weightedAvgCost,
            BigDecimal totalValue,
            BigDecimal minStockThreshold,
            boolean lowStock,
            Instant updatedAt
    ) {
    }

    public record StockMovementResponse(
            UUID id,
            UUID branchId,
            String branchNameAr,
            UUID productId,
            String sku,
            String productNameAr,
            StockMovementType movementType,
            BigDecimal quantityDelta,
            BigDecimal unitCost,
            BigDecimal totalCost,
            BigDecimal balanceAfter,
            BigDecimal wacAfter,
            String referenceType,
            UUID referenceId,
            String notes,
            Instant createdAt
    ) {
    }

    public record TransferResultResponse(
            UUID transferId,
            StockMovementResponse outMovement,
            StockMovementResponse inMovement
    ) {
    }
}
