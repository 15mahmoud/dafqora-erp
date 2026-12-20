package com.businessos.catalog;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class CatalogDtos {

    private CatalogDtos() {
    }

    public record CategoryRequest(
            @NotBlank(message = "اسم التصنيف بالعربية مطلوب")
            @Size(max = 150)
            String nameAr,

            @Size(max = 150)
            String nameEn
    ) {
    }

    public record StatusRequest(boolean active) {
    }

    public record CategoryResponse(
            UUID id,
            String nameAr,
            String nameEn,
            boolean active,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static CategoryResponse from(CategoryEntity c) {
            return new CategoryResponse(c.getId(), c.getNameAr(), c.getNameEn(), c.isActive(), c.getCreatedAt(), c.getUpdatedAt());
        }
    }

    public record ProductRequest(
            UUID categoryId,

            @NotBlank(message = "كود الصنف (SKU) مطلوب")
            @Size(max = 64)
            String sku,

            @Size(max = 64)
            String barcode,

            @NotBlank(message = "اسم الصنف بالعربية مطلوب")
            @Size(max = 255)
            String nameAr,

            @Size(max = 255)
            String nameEn,

            @NotNull(message = "وحدة القياس مطلوبة")
            UnitOfMeasure unitOfMeasure,

            Boolean allowDecimalQty,

            @NotNull(message = "سعر التكلفة الافتراضي مطلوب")
            @DecimalMin(value = "0.0000", message = "سعر التكلفة لا يمكن أن يكون سالباً")
            @Digits(integer = 15, fraction = 4)
            BigDecimal defaultCostPrice,

            @NotNull(message = "سعر البيع مطلوب")
            @DecimalMin(value = "0.0000", message = "سعر البيع لا يمكن أن يكون سالباً")
            @Digits(integer = 15, fraction = 4)
            BigDecimal sellingPrice,

            @DecimalMin(value = "0.00", message = "نسبة الضريبة غير صالحة")
            @DecimalMax(value = "100.00", message = "نسبة الضريبة لا تتجاوز 100%")
            @Digits(integer = 3, fraction = 2)
            BigDecimal taxRate,

            Boolean taxInclusive,

            @DecimalMin(value = "0.0000", message = "حد التنبيه لا يمكن أن يكون سالباً")
            @Digits(integer = 15, fraction = 4)
            BigDecimal minStockThreshold
    ) {
    }

    public record ProductBulkRequest(
            @NotEmpty @Size(max = 500)
            List<@NotNull @Valid ProductRequest> rows
    ) {
    }

    public record ProductBulkResult(int createdCount) {
    }

    public record ProductResponse(
            UUID id,
            UUID categoryId,
            String categoryNameAr,
            String sku,
            String barcode,
            String nameAr,
            String nameEn,
            UnitOfMeasure unitOfMeasure,
            boolean allowDecimalQty,
            BigDecimal defaultCostPrice,
            BigDecimal sellingPrice,
            BigDecimal taxRate,
            boolean taxInclusive,
            BigDecimal minStockThreshold,
            boolean active,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
