package com.businessos.tenant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class TenantDtos {

    private TenantDtos() {
    }

    public record CreateTenantRequest(
            @NotBlank(message = "الاسم التجاري بالعربية مطلوب")
            @Size(max = 255)
            String businessNameAr,

            @Size(max = 255)
            String businessNameEn,

            @Size(max = 50)
            String commercialRegistrationNo,

            @Size(max = 15)
            String taxRegistrationNo,

            @Size(max = 255)
            String mainBranchNameAr,

            @Size(max = 255)
            String mainBranchNameEn
    ) {
    }

    public record UpdateTenantRequest(
            @NotBlank(message = "الاسم التجاري بالعربية مطلوب")
            @Size(max = 255)
            String businessNameAr,

            @Size(max = 255)
            String businessNameEn,

            @Size(max = 50)
            String commercialRegistrationNo,

            @Size(max = 15)
            String taxRegistrationNo
    ) {
    }

    public record TenantResponse(
            UUID id,
            String businessNameAr,
            String businessNameEn,
            String commercialRegistrationNo,
            String taxRegistrationNo,
            String currency,
            TenantStatus status,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
