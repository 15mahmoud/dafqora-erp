package com.businessos.purchasing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class PurchaseDtos {
    private PurchaseDtos() {}

    public record CreateSupplier(
            @NotBlank @Size(max = 255) String nameAr,
            @Size(max = 255) String nameEn,
            @Size(max = 30) String phone,
            @Email @Size(max = 255) String email,
            @Size(max = 30) String taxNo,
            @Size(max = 2000) String address) {}

    public record Supplier(
            UUID id, String nameAr, String nameEn, String phone, String email,
            String taxNo, String address, BigDecimal currentBalance, boolean active) {}

    public record OrderLineRequest(
            @NotNull UUID productId,
            @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal quantity,
            @NotNull @DecimalMin("0.0000") @Digits(integer = 15, fraction = 4) BigDecimal unitCost,
            @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal taxRate) {}

    public record CreateOrder(
            @NotNull UUID branchId,
            @NotNull UUID supplierId,
            @NotBlank @Size(max = 64) String orderNumber,
            @Size(max = 2000) String notes,
            @NotEmpty @Size(max = 50) List<@NotNull @Valid OrderLineRequest> lines) {}

    public record ReceiptLineRequest(
            @NotNull UUID lineId,
            @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal quantity) {}

    public record PostReceipt(
            @NotNull UUID branchId,
            @NotBlank @Size(max = 64) String invoiceNumber,
            @Size(max = 2000) String notes,
            @NotEmpty @Size(max = 50) List<@NotNull @Valid ReceiptLineRequest> lines) {}

    public record OrderLine(
            UUID id, UUID productId, String productName,
            BigDecimal quantity, BigDecimal receivedQuantity, BigDecimal unitCost, BigDecimal taxRate) {}

    public record ReceiptSummary(UUID id, String invoiceNumber, BigDecimal totalAmount, Instant createdAt) {}

    public record PurchaseOrder(
            UUID id, UUID branchId, UUID supplierId, String supplierName, String orderNumber, String status,
            BigDecimal orderedTotal, BigDecimal receivedTotal, String notes, Instant createdAt,
            List<OrderLine> lines, List<ReceiptSummary> receipts) {}
}
