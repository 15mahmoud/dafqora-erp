package com.businessos.identity;

import com.businessos.common.BusinessException;
import com.businessos.tenant.TenantContextService;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Provides the authenticated caller identity and applies PostgreSQL
 * transaction-local tenant context cleanly inside {@code @Transactional} services.
 */
@Component
public class SessionContext {

    private final TenantContextService tenantContextService;

    public SessionContext(TenantContextService tenantContextService) {
        this.tenantContextService = tenantContextService;
    }

    public AuthenticatedUser requireAuthenticatedUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthenticatedUser user)) {
            throw BusinessException.unauthorized("UNAUTHORIZED", "يرجى تسجيل الدخول للمتابعة");
        }
        return user;
    }

    /**
     * Requires an active tenant-scoped {@code ACCESS} token and binds
     * {@code app.current_tenant_id} on the current database transaction.
     */
    public AuthenticatedUser requireTenantSession() {
        AuthenticatedUser user = requireAuthenticatedUser();
        if (!user.hasTenantAccess()) {
            throw BusinessException.forbidden("TENANT_SELECTION_REQUIRED", "يجب اختيار المنشأة النشطة أولاً");
        }
        tenantContextService.applyContext(user.tenantId());
        return user;
    }

    public AuthenticatedUser requireRoles(TenantRole... allowedRoles) {
        AuthenticatedUser user = requireTenantSession();
        Set<TenantRole> allowed = Set.of(allowedRoles);
        if (!allowed.contains(user.role())) {
            throw BusinessException.forbidden("INSUFFICIENT_PERMISSIONS", "ليس لديك صلاحية تنفيذ هذا الإجراء");
        }
        return user;
    }
}
