package com.businessos.identity;

import com.businessos.branch.BranchEntity;
import com.businessos.branch.BranchRepository;
import com.businessos.common.BusinessException;
import com.businessos.common.IdentifierNormalizer;
import com.businessos.identity.MembershipDtos.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
public class MembershipService {

    private final TenantMembershipRepository membershipRepository;
    private final MembershipBranchAccessRepository branchAccessRepository;
    private final UserRepository userRepository;
    private final BranchRepository branchRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final SessionContext sessionContext;

    public MembershipService(TenantMembershipRepository membershipRepository,
                             MembershipBranchAccessRepository branchAccessRepository,
                             UserRepository userRepository,
                             BranchRepository branchRepository,
                             RefreshTokenRepository refreshTokenRepository,
                             PasswordEncoder passwordEncoder,
                             SessionContext sessionContext) {
        this.membershipRepository = membershipRepository;
        this.branchAccessRepository = branchAccessRepository;
        this.userRepository = userRepository;
        this.branchRepository = branchRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.sessionContext = sessionContext;
    }

    @Transactional(readOnly = true)
    public List<MembershipResponse> listMemberships() {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER);
        List<TenantMembershipEntity> memberships =
                membershipRepository.findAllByTenantIdOrderByCreatedAtAsc(session.tenantId());

        return memberships.stream().map(m -> buildResponse(session.tenantId(), m)).toList();
    }

    @Transactional
    public MembershipResponse addMember(CreateMembershipRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        UUID tenantId = session.tenantId();

        String email = IdentifierNormalizer.normalizeEmail(request.email());
        String phone = IdentifierNormalizer.normalizePhone(request.phone());
        if (email == null && phone == null) {
            throw BusinessException.badRequest("IDENTIFIER_REQUIRED", "يجب إدخال البريد الإلكتروني أو رقم الهاتف");
        }

        UserEntity user = findOrCreateUser(email, phone, request.fullName(), request.initialPassword());

        if (membershipRepository.existsByTenantIdAndUserId(tenantId, user.getId())) {
            throw BusinessException.conflict("MEMBERSHIP_EXISTS", "هذا المستخدم مضاف بالفعل إلى المنشأة");
        }

        BranchAssignment assignment = validateAndResolveBranches(
                tenantId, request.role(), request.defaultBranchId(), request.branchIds());

        TenantMembershipEntity membership = new TenantMembershipEntity();
        membership.setTenantId(tenantId);
        membership.setUserId(user.getId());
        membership.setRole(request.role());
        membership.setDefaultBranchId(assignment.defaultBranchId());
        membership.setActive(true);

        TenantMembershipEntity saved = membershipRepository.saveAndFlush(membership);
        replaceBranchAccess(tenantId, saved.getId(), assignment.branchIds());

        return buildResponse(tenantId, saved);
    }

    @Transactional
    public MembershipResponse updateMembership(UUID membershipId, UpdateMembershipRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        UUID tenantId = session.tenantId();

        TenantMembershipEntity membership = membershipRepository.findByIdAndTenantId(membershipId, tenantId)
                .orElseThrow(() -> BusinessException.notFound("MEMBERSHIP_NOT_FOUND", "العضوية غير موجودة"));

        if (membership.getRole() == TenantRole.ROLE_OWNER
                && request.role() != TenantRole.ROLE_OWNER
                && membership.isActive()
                && membershipRepository.countByTenantIdAndRoleAndActiveTrue(tenantId, TenantRole.ROLE_OWNER) <= 1) {
            throw BusinessException.conflict("LAST_OWNER_REQUIRED", "يجب أن تبقى المنشأة بمالك نشط واحد على الأقل");
        }

        BranchAssignment assignment = validateAndResolveBranches(
                tenantId, request.role(), request.defaultBranchId(), request.branchIds());

        membership.setRole(request.role());
        membership.setDefaultBranchId(assignment.defaultBranchId());
        TenantMembershipEntity saved = membershipRepository.saveAndFlush(membership);

        replaceBranchAccess(tenantId, saved.getId(), assignment.branchIds());

        return buildResponse(tenantId, saved);
    }

    @Transactional
    public MembershipResponse updateMembershipStatus(UUID membershipId, boolean active) {
        AuthenticatedUser session = sessionContext.requireRoles(TenantRole.ROLE_OWNER);
        UUID tenantId = session.tenantId();

        TenantMembershipEntity membership = membershipRepository.findByIdAndTenantId(membershipId, tenantId)
                .orElseThrow(() -> BusinessException.notFound("MEMBERSHIP_NOT_FOUND", "العضوية غير موجودة"));

        if (!active
                && membership.getRole() == TenantRole.ROLE_OWNER
                && membership.isActive()
                && membershipRepository.countByTenantIdAndRoleAndActiveTrue(tenantId, TenantRole.ROLE_OWNER) <= 1) {
            throw BusinessException.conflict("LAST_OWNER_REQUIRED", "لا يمكن تعطيل المالك الوحيد النشط للمنشأة");
        }

        membership.setActive(active);
        TenantMembershipEntity saved = membershipRepository.save(membership);

        if (!active) {
            refreshTokenRepository.revokeAllActiveForUserAndTenant(membership.getUserId(), tenantId, Instant.now());
        }

        return buildResponse(tenantId, saved);
    }

    private UserEntity findOrCreateUser(String email, String phone, String fullName, String initialPassword) {
        Optional<UserEntity> byEmail = email != null ? userRepository.findByEmailIgnoreCase(email) : Optional.empty();
        Optional<UserEntity> byPhone = phone != null ? userRepository.findByPhone(phone) : Optional.empty();

        if (byEmail.isPresent() && byPhone.isPresent() && !byEmail.get().getId().equals(byPhone.get().getId())) {
            throw BusinessException.conflict("USER_IDENTIFIER_MISMATCH", "البريد الإلكتروني ورقم الهاتف يخصان حسابين مختلفين");
        }

        if (byEmail.isPresent()) {
            return byEmail.get();
        }
        if (byPhone.isPresent()) {
            return byPhone.get();
        }

        if (fullName == null || fullName.isBlank()) {
            throw BusinessException.badRequest("FULL_NAME_REQUIRED", "الاسم الكامل مطلوب لإنشاء حساب موظف جديد");
        }
        if (initialPassword == null || initialPassword.length() < 8) {
            throw BusinessException.badRequest("PASSWORD_REQUIRED", "كلمة المرور المبدئية مطلوبة (8 أحرف على الأقل)");
        }

        UserEntity created = new UserEntity();
        created.setEmail(email);
        created.setPhone(phone);
        created.setFullName(fullName.trim());
        created.setPasswordHash(passwordEncoder.encode(initialPassword));
        created.setActive(true);
        return userRepository.saveAndFlush(created);
    }

    private BranchAssignment validateAndResolveBranches(UUID tenantId,
                                                        TenantRole role,
                                                        UUID requestedDefaultBranchId,
                                                        List<UUID> requestedBranchIds) {
        List<BranchEntity> activeBranches = branchRepository
                .findAllByTenantIdAndActiveTrueOrderByMainBranchDescCreatedAtAsc(tenantId);
        Set<UUID> activeBranchSet = new LinkedHashSet<>();
        for (BranchEntity b : activeBranches) {
            activeBranchSet.add(b.getId());
        }

        List<UUID> assigned = new ArrayList<>();
        if (requestedBranchIds != null) {
            for (UUID bid : requestedBranchIds) {
                if (bid != null && !assigned.contains(bid)) {
                    if (!activeBranchSet.contains(bid)) {
                        throw BusinessException.badRequest("INVALID_BRANCH", "الفرع المحدد غير موجود أو غير نشط: " + bid);
                    }
                    assigned.add(bid);
                }
            }
        }

        if (role != TenantRole.ROLE_OWNER && assigned.isEmpty()) {
            throw BusinessException.badRequest("BRANCH_ASSIGNMENT_REQUIRED", "يجب تحديد فرع واحد على الأقل لهذا الدور");
        }

        UUID resolvedDefault = requestedDefaultBranchId;
        if (resolvedDefault != null) {
            if (!activeBranchSet.contains(resolvedDefault)) {
                throw BusinessException.badRequest("INVALID_DEFAULT_BRANCH", "الفرع الافتراضي غير موجود أو غير نشط");
            }
            if (role != TenantRole.ROLE_OWNER && !assigned.contains(resolvedDefault)) {
                throw BusinessException.badRequest(
                        "UNAUTHORIZED_DEFAULT_BRANCH",
                        "الفرع الافتراضي يجب أن يكون ضمن الفروع المصرح بها للعضو");
            }
            if (role == TenantRole.ROLE_OWNER && !assigned.contains(resolvedDefault)) {
                assigned.add(resolvedDefault);
            }
        } else if (!assigned.isEmpty()) {
            resolvedDefault = assigned.get(0);
        } else if (!activeBranches.isEmpty()) {
            resolvedDefault = activeBranches.get(0).getId();
            assigned.add(resolvedDefault);
        }

        return new BranchAssignment(resolvedDefault, assigned);
    }

    private void replaceBranchAccess(UUID tenantId, UUID membershipId, List<UUID> branchIds) {
        branchAccessRepository.deleteAllByTenantIdAndMembershipId(tenantId, membershipId);
        branchAccessRepository.flush();
        for (UUID branchId : branchIds) {
            MembershipBranchAccessEntity access = new MembershipBranchAccessEntity();
            access.setTenantId(tenantId);
            access.setMembershipId(membershipId);
            access.setBranchId(branchId);
            branchAccessRepository.save(access);
        }
    }

    private MembershipResponse buildResponse(UUID tenantId, TenantMembershipEntity m) {
        UserEntity user = userRepository.findById(m.getUserId())
                .orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "المستخدم غير موجود"));
        List<UUID> branchIds = branchAccessRepository.findAllByTenantIdAndMembershipId(tenantId, m.getId())
                .stream()
                .map(MembershipBranchAccessEntity::getBranchId)
                .toList();
        return new MembershipResponse(
                m.getId(),
                m.getTenantId(),
                m.getUserId(),
                user.getFullName(),
                user.getEmail(),
                user.getPhone(),
                m.getRole(),
                m.getDefaultBranchId(),
                branchIds,
                m.isActive(),
                m.getCreatedAt(),
                m.getUpdatedAt()
        );
    }

    private record BranchAssignment(UUID defaultBranchId, List<UUID> branchIds) {
    }
}
