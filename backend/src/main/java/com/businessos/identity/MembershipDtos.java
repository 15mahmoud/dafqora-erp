package com.businessos.identity;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class MembershipDtos {

    private MembershipDtos() {
    }

    public record CreateMembershipRequest(
            @Email(message = "صيغة البريد الإلكتروني غير صحيحة")
            @Size(max = 255)
            String email,

            @Size(max = 30)
            String phone,

            @Size(min = 2, max = 255)
            String fullName,

            @Size(min = 8, max = 100)
            String initialPassword,

            @NotNull(message = "الدور الوظيفي مطلوب")
            TenantRole role,

            UUID defaultBranchId,

            List<UUID> branchIds
    ) {
        public CreateMembershipRequest {
            email = email != null ? (email.trim().isEmpty() ? null : email.trim()) : null;
            phone = phone != null ? (phone.trim().isEmpty() ? null : phone.trim()) : null;
            fullName = fullName != null ? fullName.trim() : null;
        }
    }

    public record UpdateMembershipRequest(
            @NotNull(message = "الدور الوظيفي مطلوب")
            TenantRole role,

            UUID defaultBranchId,

            List<UUID> branchIds
    ) {
    }

    public record ToggleMembershipStatusRequest(boolean active) {
    }

    public record MembershipResponse(
            UUID id,
            UUID tenantId,
            UUID userId,
            String fullName,
            String email,
            String phone,
            TenantRole role,
            UUID defaultBranchId,
            List<UUID> branchIds,
            boolean active,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
