package com.businessos.identity;

import com.businessos.common.IdentifierNormalizer;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Issues JWT access tokens and stores SHA-256 hashed refresh tokens inside the
 * active tenant transaction.
 */
@Service
public class TokenIssuer {

    private final JwtService jwtService;
    private final RefreshTokenRepository refreshTokenRepository;

    public TokenIssuer(JwtService jwtService, RefreshTokenRepository refreshTokenRepository) {
        this.jwtService = jwtService;
        this.refreshTokenRepository = refreshTokenRepository;
    }

    public IssuedTokenPair issueTenantTokens(UUID userId, UUID tenantId, UUID membershipId, TenantRole role) {
        String accessToken = jwtService.generateAccessToken(userId, tenantId, membershipId, role);
        String rawRefreshToken = UUID.randomUUID() + "." + UUID.randomUUID();
        String tokenHash = IdentifierNormalizer.sha256Hex(rawRefreshToken);

        RefreshTokenEntity rt = new RefreshTokenEntity();
        rt.setUserId(userId);
        rt.setTenantId(tenantId);
        rt.setMembershipId(membershipId);
        rt.setTokenHash(tokenHash);
        rt.setExpiresAt(Instant.now().plus(jwtService.getRefreshExpirationDays(), ChronoUnit.DAYS));
        RefreshTokenEntity saved = refreshTokenRepository.save(rt);

        return new IssuedTokenPair(accessToken, rawRefreshToken, saved.getId(), jwtService.getAccessExpirationSeconds());
    }

    public record IssuedTokenPair(
            String accessToken,
            String refreshToken,
            UUID refreshTokenId,
            long expiresInSeconds
    ) {
    }
}
