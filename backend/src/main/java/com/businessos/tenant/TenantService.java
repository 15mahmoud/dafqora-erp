package com.businessos.tenant;

import com.businessos.branch.BranchEntity;
import com.businessos.branch.BranchRepository;
import com.businessos.common.BusinessException;
import com.businessos.identity.*;
import com.businessos.identity.AuthDtos.*;
import com.businessos.tenant.TenantDtos.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class TenantService {

    private final TenantRepository tenantRepository;
    private final BranchRepository branchRepository;
    private final TenantMembershipRepository membershipRepository;
    private final MembershipBranchAccessRepository branchAccessRepository;
    private final UserRepository userRepository;
    private final TenantContextService tenantContextService;
    private final TokenIssuer tokenIssuer;
    private final AuthSessionLookupRepository sessionLookupRepository;
    private final SessionContext sessionContext;

    public TenantService(TenantRepository tenantRepository,
                         BranchRepository branchRepository,
                         TenantMembershipRepository membershipRepository,
                         MembershipBranchAccessRepository branchAccessRepository,
                         UserRepository userRepository,
                         TenantContextService tenantContextService,
                         TokenIssuer tokenIssuer,
                         AuthSessionLookupRepository sessionLookupRepository,
                         SessionContext sessionContext) {
        this.tenantRepository = tenantRepository;
        this.branchRepository = branchRepository;
        this.membershipRepository = membershipRepository;
        this.branchAccessRepository = branchAccessRepository;
        this.userRepository = userRepository;
        this.tenantContextService = tenantContextService;
        this.tokenIssuer = tokenIssuer;
        this.sessionLookupRepository = sessionLookupRepository;
        this.sessionContext = sessionContext;
    }

    /**
     * Atomically creates a new tenant, its initial active main branch,
     * the creator's ROLE_OWNER membership, and branch access, then returns
     * an active tenant-scoped AuthResponse.
     */
    @Transactional
    public AuthResponse createTenant(CreateTenantRequest request) {
        AuthenticatedUser caller = sessionContext.requireAuthenticatedUser();
        UserEntity user = userRepository.findById(caller.userId())
                .filter(UserEntity::isActive)
                .orElseThrow(() -> BusinessException.unauthorized("USER_INACTIVE", "الحساب غير نشط"));

        UUID tenantId = UUID.randomUUID();
        // Bind transaction-local tenant context BEFORE inserting tenant & child rows under RLS
        tenantContextService.applyContext(tenantId);

        TenantEntity tenant = TenantEntity.createNew(
                tenantId,
                request.businessNameAr().trim(),
                trimOrNull(request.businessNameEn()),
                trimOrNull(request.commercialRegistrationNo()),
                trimOrNull(request.taxRegistrationNo())
        );
        tenantRepository.saveAndFlush(tenant);

        BranchEntity mainBranch = new BranchEntity();
        mainBranch.setTenantId(tenantId);
        mainBranch.setCode("MAIN");
        mainBranch.setNameAr(hasText(request.mainBranchNameAr())
                ? request.mainBranchNameAr().trim()
                : "الفرع الرئيسي");
        mainBranch.setNameEn(hasText(request.mainBranchNameEn())
                ? request.mainBranchNameEn().trim()
                : "Main Branch");
        mainBranch.setMainBranch(true);
        mainBranch.setActive(true);
        BranchEntity savedBranch = branchRepository.saveAndFlush(mainBranch);

        TenantMembershipEntity membership = new TenantMembershipEntity();
        membership.setTenantId(tenantId);
        membership.setUserId(user.getId());
        membership.setRole(TenantRole.ROLE_OWNER);
        membership.setDefaultBranchId(savedBranch.getId());
        membership.setActive(true);
        TenantMembershipEntity savedMembership = membershipRepository.saveAndFlush(membership);

        MembershipBranchAccessEntity branchAccess = new MembershipBranchAccessEntity();
        branchAccess.setTenantId(tenantId);
        branchAccess.setMembershipId(savedMembership.getId());
        branchAccess.setBranchId(savedBranch.getId());
        branchAccessRepository.saveAndFlush(branchAccess);

        TokenIssuer.IssuedTokenPair pair = tokenIssuer.issueTenantTokens(
                user.getId(), tenantId, savedMembership.getId(), TenantRole.ROLE_OWNER);

        List<TenantMembershipSummary> allTenants = sessionLookupRepository.listUserMemberships(user.getId())
                .stream()
                .map(v -> new TenantMembershipSummary(
                        v.membershipId(),
                        v.tenantId(),
                        v.businessNameAr(),
                        v.businessNameEn(),
                        v.currency(),
                        v.tenantStatus(),
                        v.role(),
                        v.defaultBranchId(),
                        v.membershipActive()))
                .toList();

        TenantMembershipSummary activeTenant = new TenantMembershipSummary(
                savedMembership.getId(),
                tenantId,
                tenant.getBusinessNameAr(),
                tenant.getBusinessNameEn(),
                tenant.getCurrency(),
                tenant.getStatus(),
                TenantRole.ROLE_OWNER,
                savedBranch.getId(),
                true
        );

        BranchSummary branchSummary = new BranchSummary(
                savedBranch.getId(),
                savedBranch.getCode(),
                savedBranch.getNameAr(),
                savedBranch.getNameEn(),
                true,
                true
        );

        return new AuthResponse(
                false,
                pair.accessToken(),
                pair.refreshToken(),
                null,
                pair.expiresInSeconds(),
                new UserSummary(user.getId(), user.getFullName(), user.getEmail(), user.getPhone()),
                activeTenant,
                allTenants,
                List.of(branchSummary)
        );
    }

    @Transactional(readOnly = true)
    public TenantResponse getCurrentTenant() {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        TenantEntity tenant = tenantRepository.findById(session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("TENANT_NOT_FOUND", "المنشأة غير موجودة"));
        return toResponse(tenant);
    }

    @Transactional
    public TenantResponse updateCurrentTenant(UpdateTenantRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        TenantEntity tenant = tenantRepository.findById(session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("TENANT_NOT_FOUND", "المنشأة غير موجودة"));

        tenant.setBusinessNameAr(request.businessNameAr().trim());
        tenant.setBusinessNameEn(trimOrNull(request.businessNameEn()));
        tenant.setCommercialRegistrationNo(trimOrNull(request.commercialRegistrationNo()));
        tenant.setTaxRegistrationNo(trimOrNull(request.taxRegistrationNo()));
        TenantEntity saved = tenantRepository.save(tenant);
        return toResponse(saved);
    }

    private TenantResponse toResponse(TenantEntity t) {
        return new TenantResponse(
                t.getId(),
                t.getBusinessNameAr(),
                t.getBusinessNameEn(),
                t.getCommercialRegistrationNo(),
                t.getTaxRegistrationNo(),
                t.getCurrency(),
                t.getStatus(),
                t.getCreatedAt(),
                t.getUpdatedAt()
        );
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
