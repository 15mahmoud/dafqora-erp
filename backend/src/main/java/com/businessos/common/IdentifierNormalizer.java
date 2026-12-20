package com.businessos.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Normalizes user identifiers (email and Egyptian/international phone numbers)
 * and computes SHA-256 hashes for tokens and idempotency payloads.
 */
public final class IdentifierNormalizer {

    private IdentifierNormalizer() {
    }

    public static String normalizeEmail(String email) {
        if (email == null) {
            return null;
        }
        String trimmed = email.trim().toLowerCase(Locale.ROOT);
        return trimmed.isEmpty() ? null : trimmed;
    }

    /**
     * Normalizes phone numbers by stripping whitespace, hyphens, and parentheses.
     * Converts leading +20 or 0020 Egyptian prefix to local 01... form when applicable.
     */
    public static String normalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String cleaned = phone.trim().replaceAll("[\\s\\-()]", "");
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.startsWith("+20") && cleaned.length() == 13 && cleaned.charAt(3) == '1') {
            return "0" + cleaned.substring(3);
        }
        if (cleaned.startsWith("0020") && cleaned.length() == 14 && cleaned.charAt(4) == '1') {
            return "0" + cleaned.substring(4);
        }
        return cleaned;
    }

    public static boolean looksLikeEmail(String identifier) {
        return identifier != null && identifier.contains("@");
    }

    public static String sha256Hex(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
