package com.businessos.identity;

import java.util.UUID;

/**
 * Authenticated security principal attached to {@code SecurityContextHolder}.
 */
public record AuthenticatedUser(
        UUID userId,
        UUID tenantId,
        UUID membershipId,
        TenantRole role,
        JwtTokenType tokenType
) {
    public boolean hasTenantAccess() {
        return tokenType == JwtTokenType.ACCESS && tenantId != null && membershipId != null && role != null;
    }
}
