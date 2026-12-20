package com.businessos.identity;

import com.businessos.tenant.TenantStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Executes tightly scoped SECURITY DEFINER PostgreSQL lookup functions for
 * pre-tenant login/selection, live session validation, and refresh token lookup.
 *
 * <p>Direct table SELECTs without an active {@code app.current_tenant_id}
 * fail closed under FORCE ROW LEVEL SECURITY, so these functions bridge the
 * pre-context authentication boundary safely.
 */
@Repository
public class AuthSessionLookupRepository {

    private final JdbcTemplate jdbcTemplate;

    public AuthSessionLookupRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<UserMembershipView> listUserMemberships(UUID userId) {
        return jdbcTemplate.query(
                "SELECT membership_id, tenant_id, business_name_ar, business_name_en, currency, " +
                "tenant_status, role, default_branch_id, membership_active " +
                "FROM auth_list_user_memberships(?)",
                (rs, rowNum) -> new UserMembershipView(
                        rs.getObject("membership_id", UUID.class),
                        rs.getObject("tenant_id", UUID.class),
                        rs.getString("business_name_ar"),
                        rs.getString("business_name_en"),
                        rs.getString("currency"),
                        TenantStatus.valueOf(rs.getString("tenant_status")),
                        TenantRole.valueOf(rs.getString("role")),
                        rs.getObject("default_branch_id", UUID.class),
                        rs.getBoolean("membership_active")
                ),
                userId
        );
    }

    public Optional<SessionMembershipView> findSessionMembership(UUID userId, UUID tenantId) {
        List<SessionMembershipView> rows = jdbcTemplate.query(
                "SELECT user_active, membership_id, membership_active, role, default_branch_id, " +
                "tenant_status, business_name_ar, business_name_en, currency " +
                "FROM auth_get_session_membership(?, ?)",
                (rs, rowNum) -> new SessionMembershipView(
                        rs.getBoolean("user_active"),
                        rs.getObject("membership_id", UUID.class),
                        rs.getBoolean("membership_active"),
                        TenantRole.valueOf(rs.getString("role")),
                        rs.getObject("default_branch_id", UUID.class),
                        TenantStatus.valueOf(rs.getString("tenant_status")),
                        rs.getString("business_name_ar"),
                        rs.getString("business_name_en"),
                        rs.getString("currency")
                ),
                userId, tenantId
        );
        return rows.stream().findFirst();
    }

    public Optional<RefreshTokenView> findRefreshTokenByHash(String tokenHash) {
        List<RefreshTokenView> rows = jdbcTemplate.query(
                "SELECT id, user_id, tenant_id, membership_id, expires_at, revoked_at " +
                "FROM auth_find_refresh_token(?)",
                (rs, rowNum) -> new RefreshTokenView(
                        rs.getObject("id", UUID.class),
                        rs.getObject("user_id", UUID.class),
                        rs.getObject("tenant_id", UUID.class),
                        rs.getObject("membership_id", UUID.class),
                        rs.getObject("expires_at", java.time.OffsetDateTime.class).toInstant(),
                        rs.getObject("revoked_at", java.time.OffsetDateTime.class) != null
                                ? rs.getObject("revoked_at", java.time.OffsetDateTime.class).toInstant()
                                : null
                ),
                tokenHash
        );
        return rows.stream().findFirst();
    }

    public record UserMembershipView(
            UUID membershipId,
            UUID tenantId,
            String businessNameAr,
            String businessNameEn,
            String currency,
            TenantStatus tenantStatus,
            TenantRole role,
            UUID defaultBranchId,
            boolean membershipActive
    ) {
    }

    public record SessionMembershipView(
            boolean userActive,
            UUID membershipId,
            boolean membershipActive,
            TenantRole role,
            UUID defaultBranchId,
            TenantStatus tenantStatus,
            String businessNameAr,
            String businessNameEn,
            String currency
    ) {
    }

    public record RefreshTokenView(
            UUID id,
            UUID userId,
            UUID tenantId,
            UUID membershipId,
            Instant expiresAt,
            Instant revokedAt
    ) {
    }
}
