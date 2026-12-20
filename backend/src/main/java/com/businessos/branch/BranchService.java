package com.businessos.branch;

import com.businessos.branch.BranchDtos.*;
import com.businessos.common.BusinessException;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.MembershipBranchAccessRepository;
import com.businessos.identity.SessionContext;
import com.businessos.identity.TenantRole;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class BranchService {

    private final BranchRepository branchRepository;
    private final BranchAuthorizationService branchAuthorizationService;
    private final MembershipBranchAccessRepository branchAccessRepository;
    private final SessionContext sessionContext;

    public BranchService(BranchRepository branchRepository,
                         BranchAuthorizationService branchAuthorizationService,
                         MembershipBranchAccessRepository branchAccessRepository,
                         SessionContext sessionContext) {
        this.branchRepository = branchRepository;
        this.branchAuthorizationService = branchAuthorizationService;
        this.branchAccessRepository = branchAccessRepository;
        this.sessionContext = sessionContext;
    }

    @Transactional(readOnly = true)
    public List<BranchResponse> listBranches() {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        if (session.role() == TenantRole.ROLE_OWNER) {
            return branchRepository.findAllByTenantIdOrderByMainBranchDescCreatedAtAsc(session.tenantId())
                    .stream()
                    .map(BranchResponse::from)
                    .toList();
        }
        List<UUID> allowedIds = branchAccessRepository
                .findAllByTenantIdAndMembershipId(session.tenantId(), session.membershipId())
                .stream()
                .map(a -> a.getBranchId())
                .toList();
        return branchRepository.findAllByTenantIdAndActiveTrueOrderByMainBranchDescCreatedAtAsc(session.tenantId())
                .stream()
                .filter(b -> allowedIds.contains(b.getId()))
                .map(BranchResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public BranchResponse getBranch(UUID branchId) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        BranchEntity branch = branchAuthorizationService.requireBranchAccess(session, branchId, false);
        return BranchResponse.from(branch);
    }

    @Transactional
    public BranchResponse createBranch(CreateBranchRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        String code = request.code().trim().toUpperCase(Locale.ROOT);
        if (branchRepository.existsByTenantIdAndCodeIgnoreCase(session.tenantId(), code)) {
            throw BusinessException.conflict("DUPLICATE_BRANCH_CODE", "كود الفرع مستخدم بالفعل في هذه المنشأة");
        }

        if (request.mainBranch()) {
            demoteExistingMainBranch(session.tenantId(), null);
        }

        BranchEntity branch = new BranchEntity();
        branch.setTenantId(session.tenantId());
        branch.setCode(code);
        branch.setNameAr(request.nameAr().trim());
        branch.setNameEn(trimOrNull(request.nameEn()));
        branch.setPhone(trimOrNull(request.phone()));
        branch.setGovernorate(trimOrNull(request.governorate()));
        branch.setCity(trimOrNull(request.city()));
        branch.setStreetAddress(trimOrNull(request.streetAddress()));
        branch.setMainBranch(request.mainBranch());
        branch.setActive(true);

        return BranchResponse.from(branchRepository.save(branch));
    }

    @Transactional
    public BranchResponse updateBranch(UUID branchId, UpdateBranchRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        BranchEntity branch = branchRepository.findByIdAndTenantId(branchId, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("BRANCH_NOT_FOUND", "الفرع غير موجود"));

        if (branch.isMainBranch() && !request.mainBranch()) {
            throw BusinessException.badRequest(
                    "MAIN_BRANCH_REQUIRED",
                    "لا يمكن إلغاء صفة الفرع الرئيسي مباشرة؛ قم بتعيين فرع آخر كرئيسي بدلاً منه");
        }

        if (request.mainBranch() && !branch.isMainBranch()) {
            if (!branch.isActive()) {
                throw BusinessException.badRequest("INACTIVE_BRANCH_CANNOT_BE_MAIN", "لا يمكن تعيين فرع غير نشط كفرع رئيسي");
            }
            demoteExistingMainBranch(session.tenantId(), branch.getId());
        }

        branch.setNameAr(request.nameAr().trim());
        branch.setNameEn(trimOrNull(request.nameEn()));
        branch.setPhone(trimOrNull(request.phone()));
        branch.setGovernorate(trimOrNull(request.governorate()));
        branch.setCity(trimOrNull(request.city()));
        branch.setStreetAddress(trimOrNull(request.streetAddress()));
        branch.setMainBranch(request.mainBranch());

        return BranchResponse.from(branchRepository.save(branch));
    }

    @Transactional
    public BranchResponse updateBranchStatus(UUID branchId, boolean active) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        BranchEntity branch = branchRepository.findByIdAndTenantId(branchId, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("BRANCH_NOT_FOUND", "الفرع غير موجود"));

        if (!active && branch.isMainBranch()) {
            throw BusinessException.conflict(
                    "CANNOT_DEACTIVATE_MAIN_BRANCH",
                    "لا يمكن تعطيل الفرع الرئيسي النشط للمنشأة");
        }

        branch.setActive(active);
        return BranchResponse.from(branchRepository.save(branch));
    }

    private void demoteExistingMainBranch(UUID tenantId, UUID keepBranchId) {
        List<BranchEntity> existing = branchRepository.findAllByTenantIdOrderByMainBranchDescCreatedAtAsc(tenantId);
        for (BranchEntity b : existing) {
            if (b.isMainBranch() && (keepBranchId == null || !b.getId().equals(keepBranchId))) {
                b.setMainBranch(false);
                branchRepository.saveAndFlush(b);
            }
        }
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
