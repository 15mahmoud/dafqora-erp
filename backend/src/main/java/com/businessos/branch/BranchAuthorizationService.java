package com.businessos.branch;

import com.businessos.common.BusinessException;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.MembershipBranchAccessRepository;
import com.businessos.identity.TenantRole;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Service-layer branch authorization guard.
 *
 * <p>Validates both tenant ownership of the branch (via RLS + tenant_id lookup)
 * and the user's branch assignment ({@code ROLE_OWNER} may access all active
 * tenant branches; all other roles require explicit {@code membership_branch_access}).
 */
@Service
public class BranchAuthorizationService {

    private final BranchRepository branchRepository;
    private final MembershipBranchAccessRepository branchAccessRepository;

    public BranchAuthorizationService(BranchRepository branchRepository,
                                      MembershipBranchAccessRepository branchAccessRepository) {
        this.branchRepository = branchRepository;
        this.branchAccessRepository = branchAccessRepository;
    }

    public BranchEntity requireActiveBranchAccess(AuthenticatedUser session, UUID branchId) {
        return requireBranchAccess(session, branchId, true);
    }

    public BranchEntity requireBranchAccess(AuthenticatedUser session, UUID branchId, boolean requireActive) {
        if (branchId == null) {
            throw BusinessException.badRequest("BRANCH_REQUIRED", "يجب تحديد الفرع");
        }
        BranchEntity branch = branchRepository.findByIdAndTenantId(branchId, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("BRANCH_NOT_FOUND", "الفرع غير موجود"));

        if (requireActive && !branch.isActive()) {
            throw BusinessException.forbidden("BRANCH_INACTIVE", "هذا الفرع غير نشط حالياً");
        }

        if (session.role() != TenantRole.ROLE_OWNER) {
            boolean assigned = branchAccessRepository.existsByTenantIdAndMembershipIdAndBranchId(
                    session.tenantId(), session.membershipId(), branchId);
            if (!assigned) {
                throw BusinessException.forbidden("BRANCH_ACCESS_DENIED", "ليس لديك صلاحية الوصول إلى هذا الفرع");
            }
        }
        return branch;
    }

    public List<UUID> getAccessibleActiveBranchIds(AuthenticatedUser session) {
        if (session.role() == TenantRole.ROLE_OWNER) {
            return branchRepository.findAllByTenantIdAndActiveTrueOrderByMainBranchDescCreatedAtAsc(session.tenantId())
                    .stream()
                    .map(BranchEntity::getId)
                    .toList();
        }
        List<UUID> assignedIds = branchAccessRepository
                .findAllByTenantIdAndMembershipId(session.tenantId(), session.membershipId())
                .stream()
                .map(a -> a.getBranchId())
                .toList();
        if (assignedIds.isEmpty()) {
            return List.of();
        }
        return branchRepository.findAllByTenantIdAndActiveTrueOrderByMainBranchDescCreatedAtAsc(session.tenantId())
                .stream()
                .map(BranchEntity::getId)
                .filter(assignedIds::contains)
                .toList();
    }
}
