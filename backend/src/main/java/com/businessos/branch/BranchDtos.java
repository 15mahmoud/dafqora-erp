package com.businessos.branch;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class BranchDtos {

    private BranchDtos() {
    }

    public record CreateBranchRequest(
            @NotBlank(message = "كود الفرع مطلوب")
            @Size(max = 30, message = "كود الفرع طويل جداً")
            String code,

            @NotBlank(message = "اسم الفرع بالعربية مطلوب")
            @Size(max = 255)
            String nameAr,

            @Size(max = 255)
            String nameEn,

            @Size(max = 30)
            String phone,

            @Size(max = 100)
            String governorate,

            @Size(max = 100)
            String city,

            String streetAddress,

            boolean mainBranch
    ) {
    }

    public record UpdateBranchRequest(
            @NotBlank(message = "اسم الفرع بالعربية مطلوب")
            @Size(max = 255)
            String nameAr,

            @Size(max = 255)
            String nameEn,

            @Size(max = 30)
            String phone,

            @Size(max = 100)
            String governorate,

            @Size(max = 100)
            String city,

            String streetAddress,

            boolean mainBranch
    ) {
    }

    public record ToggleBranchStatusRequest(boolean active) {
    }

    public record BranchResponse(
            UUID id,
            UUID tenantId,
            String code,
            String nameAr,
            String nameEn,
            String phone,
            String governorate,
            String city,
            String streetAddress,
            boolean mainBranch,
            boolean active,
            Instant createdAt,
            Instant updatedAt
    ) {
        public static BranchResponse from(BranchEntity b) {
            return new BranchResponse(
                    b.getId(),
                    b.getTenantId(),
                    b.getCode(),
                    b.getNameAr(),
                    b.getNameEn(),
                    b.getPhone(),
                    b.getGovernorate(),
                    b.getCity(),
                    b.getStreetAddress(),
                    b.isMainBranch(),
                    b.isActive(),
                    b.getCreatedAt(),
                    b.getUpdatedAt()
            );
        }
    }
}
