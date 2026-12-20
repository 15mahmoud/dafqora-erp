package com.businessos.tenant;

/**
 * Holds the current tenant identifier for the active request thread.
 *
 * <p>Must be set at the beginning of every tenant-scoped request or transaction
 * and cleared in a {@code finally} block to prevent context leakage across
 * pooled web server threads.
 *
 * <p>The database-level tenant context is propagated inside transactions via
 * {@code set_config('app.current_tenant_id', value, true)} which resets
 * automatically on transaction commit or rollback ({@code is_local = true}).
 */
public final class TenantContext {

    private static final ThreadLocal<String> CURRENT_TENANT = new ThreadLocal<>();

    private TenantContext() {
        // utility class – no instances
    }

    /**
     * Sets the current tenant identifier for the calling thread.
     *
     * @param tenantId UUID string of the active tenant; must not be blank.
     * @throws IllegalArgumentException if {@code tenantId} is null or blank.
     */
    public static void set(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be null or blank");
        }
        CURRENT_TENANT.set(tenantId);
    }

    /**
     * Returns the current tenant identifier, or {@code null} if none is set.
     */
    public static String get() {
        return CURRENT_TENANT.get();
    }

    /**
     * Returns {@code true} if a tenant context is currently set.
     */
    public static boolean isPresent() {
        String val = CURRENT_TENANT.get();
        return val != null && !val.isBlank();
    }

    /**
     * Clears the current tenant identifier.
     * Always call this in a {@code finally} block to prevent context leakage.
     */
    public static void clear() {
        CURRENT_TENANT.remove();
    }
}
