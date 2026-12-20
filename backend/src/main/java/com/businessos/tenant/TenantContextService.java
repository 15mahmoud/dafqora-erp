package com.businessos.tenant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Sets the PostgreSQL session-local variable {@code app.current_tenant_id}
 * on the current transaction-bound connection so that RLS policies can
 * evaluate it.
 *
 * <h3>How it works</h3>
 * <pre>
 *   SELECT set_config('app.current_tenant_id', :tenantId, true);
 * </pre>
 * The third argument {@code true} means <em>is_local</em>: the value is
 * automatically cleared when the transaction ends (commit or rollback).
 * This prevents tenant context from leaking across connection-pool borrows.
 *
 * <h3>Usage in services</h3>
 * <pre>{@code
 *   @Transactional
 *   public void doSomething(UUID tenantId) {
 *       tenantContextService.applyContext(tenantId);
 *       // ... all JPA/JDBC calls inside this transaction see the correct tenant
 *   }
 * }</pre>
 *
 * <p>The caller is responsible for setting {@link TenantContext} before
 * calling this service so that the thread-local and the DB session stay
 * in sync.
 */
@Component
public class TenantContextService {

    private static final String SET_CONFIG_SQL =
            "SELECT set_config('app.current_tenant_id', ?, true)";

    private final JdbcTemplate jdbcTemplate;

    public TenantContextService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Applies the given tenant ID to the current PostgreSQL transaction.
     * Must be called <strong>inside</strong> an active {@code @Transactional}
     * boundary so the connection is already pinned.
     *
     * @param tenantId the tenant UUID to activate.
     * @throws IllegalArgumentException if {@code tenantId} is null.
     */
    public void applyContext(UUID tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId must not be null");
        }
        jdbcTemplate.queryForObject(SET_CONFIG_SQL, String.class, tenantId.toString());
        TenantContext.set(tenantId.toString());
    }

    /**
     * Clears the in-JVM {@link TenantContext}.
     * The PostgreSQL session variable resets automatically on transaction end;
     * this method only cleans the thread-local side.
     */
    public void clearContext() {
        TenantContext.clear();
    }
}
