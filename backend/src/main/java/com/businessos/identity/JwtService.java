package com.businessos.identity;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private final JwtProperties properties;
    private final SecretKey signingKey;

    public JwtService(JwtProperties properties) {
        this.properties = properties;
        this.signingKey = deriveSigningKey(properties.getSecret());
    }

    public String generateAccessToken(UUID userId, UUID tenantId, UUID membershipId, TenantRole role) {
        Instant now = Instant.now();
        Instant exp = now.plus(properties.getAccessExpirationMinutes(), ChronoUnit.MINUTES);

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .issuer(properties.getIssuer())
                .subject(userId.toString())
                .claim("typ", JwtTokenType.ACCESS.name())
                .claim("tid", tenantId.toString())
                .claim("mid", membershipId.toString())
                .claim("role", role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey)
                .compact();
    }

    public String generateTenantSelectionToken(UUID userId) {
        Instant now = Instant.now();
        Instant exp = now.plus(properties.getSelectionExpirationMinutes(), ChronoUnit.MINUTES);

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .issuer(properties.getIssuer())
                .subject(userId.toString())
                .claim("typ", JwtTokenType.TENANT_SELECTION.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey)
                .compact();
    }

    public AuthenticatedUser parseAndValidate(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(properties.getIssuer())
                .build()
                .parseSignedClaims(token)
                .getPayload();

        UUID userId = UUID.fromString(claims.getSubject());
        JwtTokenType tokenType = JwtTokenType.valueOf(claims.get("typ", String.class));

        if (tokenType == JwtTokenType.ACCESS) {
            UUID tenantId = UUID.fromString(claims.get("tid", String.class));
            UUID membershipId = UUID.fromString(claims.get("mid", String.class));
            TenantRole role = TenantRole.valueOf(claims.get("role", String.class));
            return new AuthenticatedUser(userId, tenantId, membershipId, role, tokenType);
        }

        return new AuthenticatedUser(userId, null, null, null, JwtTokenType.TENANT_SELECTION);
    }

    private SecretKey deriveSigningKey(String rawSecret) {
        if (rawSecret == null || rawSecret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET environment variable must be configured");
        }
        byte[] keyBytes;
        try {
            byte[] decoded = Decoders.BASE64.decode(rawSecret.trim());
            keyBytes = decoded.length >= 32 ? decoded : rawSecret.getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            keyBytes = rawSecret.getBytes(StandardCharsets.UTF_8);
        }
        if (keyBytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 256 bits (32 bytes)");
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }

    public long getAccessExpirationSeconds() {
        return properties.getAccessExpirationMinutes() * 60;
    }

    public long getRefreshExpirationDays() {
        return properties.getRefreshExpirationDays();
    }

    public boolean isJwtException(Throwable t) {
        return t instanceof JwtException || t instanceof IllegalArgumentException;
    }
}
