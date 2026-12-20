package com.businessos.finance;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class FinanceDtos {
    private FinanceDtos() {}
    public enum Method { CASH, CARD, BANK_TRANSFER, INSTAPAY, WALLET }
    public record RecordCount(@NotNull UUID branchId, @NotNull LocalDate date,
                              @NotNull @DecimalMin("0") @Digits(integer=15,fraction=4) BigDecimal actualCash,
                              @NotNull @Digits(integer=15,fraction=4) BigDecimal actualNonCash,
                              @Size(max=500) String reason) {}
    public record Review(@NotNull UUID branchId, @NotNull LocalDate date,
                         @NotBlank @Size(max=500) String reason) {}
    public record Pay(@NotNull UUID branchId, @NotNull UUID supplierId,
                      @NotNull @DecimalMin("0.0001") @Digits(integer=15,fraction=4) BigDecimal amount,
                      @NotNull Method method, @Size(max=255) String referenceNote) {}
    public record Reverse(@NotNull UUID branchId, @NotBlank @Size(max=255) String reason) {}
    public record Payment(UUID id, UUID branchId, UUID supplierId, BigDecimal amount,
                          Method method, String direction, String referenceNote, UUID reversesPaymentId,
                          boolean reversed, UUID createdBy, Instant createdAt) {}
    public record SupplierPayments(UUID branchId, UUID supplierId, BigDecimal dueAmount, List<Payment> entries) {}
    public record Event(UUID id, String eventType, UUID countEventId, BigDecimal expectedCash,
                        BigDecimal expectedNonCash, BigDecimal actualCash, BigDecimal actualNonCash,
                        long sourceCount, String reason, UUID createdBy, Instant createdAt) {}
    public record Day(UUID branchId, LocalDate date, BigDecimal expectedCash, BigDecimal expectedNonCash,
                      BigDecimal reportedCash, BigDecimal reportedNonCash, BigDecimal cashDifference,
                      BigDecimal nonCashDifference, String status, String reviewReason, List<Event> entries) {}
}
