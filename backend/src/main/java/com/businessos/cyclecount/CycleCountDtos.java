package com.businessos.cyclecount;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class CycleCountDtos {
    public enum Status { DRAFT, SUBMITTED, APPROVED, REJECTED }
    public record Start(@NotNull UUID branchId, @NotEmpty @Size(max=100) List<@NotNull UUID> productIds) {}
    public record Actual(@NotNull UUID productId, @NotNull @DecimalMin("0") @Digits(integer=15,fraction=4) BigDecimal actualQuantity,
                         @Size(max=500) String reason) {}
    public record Submit(@NotEmpty @Size(max=100) List<@Valid @NotNull Actual> lines) {}
    public record Reject(@NotBlank @Size(max=500) String reason) {}
    public record Line(UUID productId,String productName,BigDecimal expectedQuantity,BigDecimal actualQuantity,
                       BigDecimal variance,String reason,UUID movementId) {}
    public record Count(UUID id,UUID branchId,LocalDate countDate,Status status,OffsetDateTime createdAt,UUID createdBy,
                        OffsetDateTime submittedAt,UUID submittedBy,OffsetDateTime reviewedAt,UUID reviewedBy,
                        String reviewNote,List<Line> lines) {}
    private CycleCountDtos() {}
}
