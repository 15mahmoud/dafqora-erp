package com.businessos.onboarding;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class OpeningDtos {
    private OpeningDtos() {}

    public record Request(
            @NotNull UUID branchId,
            @Size(max = 5000) List<@NotNull @Valid StockRow> inventory,
            @Size(max = 2000) List<@NotNull @Valid DebtRow> receivables,
            @Size(max = 2000) List<@NotNull @Valid DebtRow> payables
    ) {
        public Request {
            inventory = inventory == null ? List.of() : inventory;
            receivables = receivables == null ? List.of() : receivables;
            payables = payables == null ? List.of() : payables;
        }
    }

    public record StockRow(
            @NotNull UUID productId,
            @NotNull @Positive @Digits(integer = 15, fraction = 4) BigDecimal quantity,
            @NotNull @PositiveOrZero @Digits(integer = 15, fraction = 4) BigDecimal unitCost
    ) {}

    public record DebtRow(
            @NotNull UUID partyId,
            @NotNull @Positive @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotBlank @Size(max = 80) String reference,
            LocalDate dueDate
    ) {}

    public record Summary(
            UUID batchId, UUID branchId, int inventoryCount, int receivablesCount, int payablesCount,
            BigDecimal inventoryValue, BigDecimal receivablesTotal, BigDecimal payablesTotal
    ) {}

    public record Debt(
            UUID id, UUID partyId, String reference, LocalDate dueDate,
            BigDecimal amount, BigDecimal paidAmount, BigDecimal outstanding
    ) {}

    public enum PaymentMethod { CASH, CARD, BANK_TRANSFER, INSTAPAY, WALLET }

    public record ReceiptRequest(@NotNull UUID branchId,
            @NotNull @Positive @Digits(integer = 15, fraction = 4) BigDecimal amount,
            @NotNull PaymentMethod method, @Size(max = 255) String referenceNote) {}

    public record Payment(UUID paymentId, BigDecimal amount, PaymentMethod method,
                          String referenceNote, String status, OffsetDateTime createdAt) {}

    public record Receipt(Debt receivable, Payment payment) {}

    public record Details(Summary summary, List<Debt> receivables, List<Debt> payables) {}
}
