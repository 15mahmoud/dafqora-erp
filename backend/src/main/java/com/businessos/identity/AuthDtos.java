package com.businessos.identity;

import com.businessos.tenant.TenantStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @Email(message = "صيغة البريد الإلكتروني غير صحيحة")
            @Size(max = 255)
            String email,

            @Size(max = 30, message = "رقم الهاتف طويل جداً")
            String phone,

            @NotBlank(message = "كلمة المرور مطلوبة")
            @Size(min = 8, max = 100, message = "كلمة المرور يجب أن تكون 8 أحرف على الأقل")
            String password,

            @NotBlank(message = "الاسم الكامل مطلوب")
            @Size(min = 2, max = 255, message = "الاسم الكامل غير صالح")
            String fullName
    ) {
        public RegisterRequest {
            email = email != null ? (email.trim().isEmpty() ? null : email.trim()) : null;
            phone = phone != null ? (phone.trim().isEmpty() ? null : phone.trim()) : null;
            fullName = fullName != null ? fullName.trim() : null;
        }
    }

    public record LoginRequest(
            @NotBlank(message = "البريد الإلكتروني أو رقم الهاتف مطلوب")
            String identifier,

            @NotBlank(message = "كلمة المرور مطلوبة")
            String password
    ) {
        public LoginRequest {
            identifier = identifier != null ? identifier.trim() : null;
        }
    }

    public record SelectTenantRequest(
            @NotNull(message = "معرف المنشأة مطلوب")
            UUID tenantId
    ) {
    }

    public record RefreshRequest(
            @NotBlank(message = "رمز التحديث مطلوب")
            String refreshToken
    ) {
    }

    public record LogoutRequest(
            String refreshToken
    ) {
    }

    public record UpdateProfileRequest(
            @NotBlank(message = "الاسم الكامل مطلوب")
            @Size(min = 2, max = 255)
            String fullName
    ) {
    }

    public record ChangePasswordRequest(
            @NotBlank(message = "كلمة المرور الحالية مطلوبة")
            String currentPassword,

            @NotBlank(message = "كلمة المرور الجديدة مطلوبة")
            @Size(min = 8, max = 100, message = "كلمة المرور يجب أن تكون 8 أحرف على الأقل")
            String newPassword
    ) {
    }

    public record UserSummary(
            UUID id,
            String fullName,
            String email,
            String phone
    ) {
    }

    public record TenantMembershipSummary(
            UUID membershipId,
            UUID tenantId,
            String businessNameAr,
            String businessNameEn,
            String currency,
            TenantStatus status,
            TenantRole role,
            UUID defaultBranchId,
            boolean active
    ) {
    }

    public record BranchSummary(
            UUID id,
            String code,
            String nameAr,
            String nameEn,
            boolean mainBranch,
            boolean active
    ) {
    }

    public record AuthResponse(
            boolean requiresTenantSelection,
            String accessToken,
            String refreshToken,
            String selectionToken,
            long expiresInSeconds,
            UserSummary user,
            TenantMembershipSummary activeTenant,
            List<TenantMembershipSummary> tenants,
            List<BranchSummary> accessibleBranches
    ) {
    }

    public record MeResponse(
            UserSummary user,
            TenantMembershipSummary activeTenant,
            List<TenantMembershipSummary> tenants,
            List<BranchSummary> accessibleBranches
    ) {
    }
}
