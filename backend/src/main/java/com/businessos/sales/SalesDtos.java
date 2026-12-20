package com.businessos.sales;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class SalesDtos {
    private SalesDtos() {}

    public record CreateCustomer(@NotBlank @Size(max = 255) String nameAr,
                                 @Size(max = 255) String nameEn,
                                 @Size(max = 30) String phone) {}

    public record Customer(UUID id, String nameAr, String nameEn, String phone) {}

    public record NewSale(@NotNull UUID branchId, @NotNull UUID customerId,
                          @NotEmpty @Size(max = 100) List<@NotNull @Valid NewLine> items,
                          @Size(max = 1000) String notes, @JsonInclude(JsonInclude.Include.NON_NULL) Fulfillment fulfillment,
                          @Size(max = 255) @JsonInclude(JsonInclude.Include.NON_NULL) String creditOverrideReason) {}

    public record NewLine(@NotNull UUID productId,
                          @NotNull @DecimalMin("0.0001") @Digits(integer = 12, fraction = 4) BigDecimal quantity,
                          @DecimalMin("0") @Digits(integer = 12, fraction = 4) BigDecimal unitPrice, @JsonInclude(JsonInclude.Include.NON_NULL) SaleUnit unit) {}

    public enum Fulfillment { IMMEDIATE, DEFERRED }
    public enum SaleUnit { PIECE, CARTON }
    public enum DeliveryStatus { PENDING, PARTIAL, DELIVERED }

    public record SetPackaging(@NotNull @Min(2) @Max(1000000) Integer unitsPerCarton) {}
    public record Packaging(UUID productId, Integer unitsPerCarton) {}
    public record SetCustomerPrice(@NotNull @DecimalMin("0") @Digits(integer = 12, fraction = 4) BigDecimal unitPrice) {}
    public record CustomerPrice(UUID customerId, UUID productId, BigDecimal unitPrice, boolean custom) {}

    public record SetCreditLimit(@JsonProperty(required = true) @DecimalMin("0") @Digits(integer = 15, fraction = 4) BigDecimal creditLimit) {}
    public record Credit(UUID customerId, UUID branchId, BigDecimal creditLimit, BigDecimal exposure) {}

    public record NewDelivery(@NotEmpty @Size(max = 100) List<@NotNull @Valid DeliveryLine> items) {}
    public record DeliveryLine(@NotNull UUID lineId,
                               @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal quantity) {}

    public enum PaymentMethod { CASH, CARD, BANK_TRANSFER, INSTAPAY, WALLET }

    public record NewPayment(@NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal amount,
                             @NotNull PaymentMethod method,
                             @Size(max = 255) String referenceNote) {}

    public record NewReturn(@NotEmpty @Size(max = 100) List<@NotNull @Valid ReturnLine> items,
                            @NotBlank @Size(max = 255) String reason) {}

    public record ReturnLine(@NotNull UUID lineId,
                             @NotNull @DecimalMin("0.0001") @Digits(integer = 15, fraction = 4) BigDecimal quantity) {}

    public record Line(UUID id, UUID productId, String productName, BigDecimal quantity, BigDecimal unitPrice,
                       BigDecimal lineTotal, BigDecimal returnedQuantity, SaleUnit unit, BigDecimal orderedUnits, Integer unitsPerCarton, BigDecimal deliveredQuantity) {
        public Line {
            // Cached results written by V11 describe already delivered piece sales.
            if (unit == null) unit = SaleUnit.PIECE;
            if (orderedUnits == null) orderedUnits = quantity;
            if (deliveredQuantity == null) deliveredQuantity = quantity;
        }
    }

    public record Sale(UUID id, UUID branchId, UUID customerId, String customerName, String documentNumber,
                       BigDecimal totalAmount, BigDecimal paidAmount, BigDecimal returnedAmount, BigDecimal dueAmount,
                       String notes, Instant createdAt, List<Line> items, BigDecimal orderedAmount, DeliveryStatus deliveryStatus) {
        public Sale {
            if (orderedAmount == null) orderedAmount = totalAmount;
            if (deliveryStatus == null) deliveryStatus = DeliveryStatus.DELIVERED;
        }
    }
}
