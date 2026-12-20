package com.businessos.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Ensures financial and inventory-mutating operations cannot be duplicated
 * via retries or concurrent duplicate submissions using PostgreSQL advisory locks
 * and the RLS-protected {@code idempotency_keys} table.
 */
@Service
public class IdempotencyService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public IdempotencyService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Executes {@code action} idempotently within the active tenant transaction.
     * If {@code key} is null/blank, executes directly without deduplication.
     */
    public <T> T execute(UUID tenantId,
                         String scope,
                         String key,
                         Object requestPayload,
                         Supplier<T> action,
                         Class<T> responseType) {
        if (key == null || key.isBlank()) {
            return action.get();
        }
        String normalizedKey = key.trim();
        if (normalizedKey.length() > 128) {
            throw BusinessException.badRequest("INVALID_IDEMPOTENCY_KEY", "مفتاح التكرار يتجاوز الطول المسموح");
        }

        String requestHash = hashPayload(requestPayload);

        // Serialize concurrent retries sharing the exact (tenant, scope, key)
        jdbcTemplate.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtext(?))",
                Object.class,
                tenantId + ":" + scope + ":" + normalizedKey);

        List<ExistingRecord> existing = jdbcTemplate.query(
                "SELECT request_hash, response_body FROM idempotency_keys " +
                "WHERE tenant_id = ? AND scope = ? AND idempotency_key = ?",
                (rs, rowNum) -> new ExistingRecord(rs.getString("request_hash"), rs.getString("response_body")),
                tenantId, scope, normalizedKey);

        if (!existing.isEmpty()) {
            ExistingRecord record = existing.get(0);
            if (!record.requestHash().equals(requestHash)) {
                throw BusinessException.conflict(
                        "IDEMPOTENCY_KEY_REUSE",
                        "تم استخدام نفس مفتاح الطلب لعملية مختلفة");
            }
            return deserialize(record.responseBody(), responseType);
        }

        T result = action.get();
        String serialized = serialize(result);

        jdbcTemplate.update(
                "INSERT INTO idempotency_keys (tenant_id, idempotency_key, scope, request_hash, response_status, response_body) " +
                "VALUES (?, ?, ?, ?, 200, ?)",
                tenantId, normalizedKey, scope, requestHash, serialized);

        return result;
    }

    private String hashPayload(Object payload) {
        if (payload == null) {
            return IdentifierNormalizer.sha256Hex("");
        }
        try {
            return IdentifierNormalizer.sha256Hex(objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException e) {
            return IdentifierNormalizer.sha256Hex(String.valueOf(payload));
        }
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize idempotent response", e);
        }
    }

    private <T> T deserialize(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to deserialize cached idempotent response", e);
        }
    }

    private record ExistingRecord(String requestHash, String responseBody) {
    }
}
