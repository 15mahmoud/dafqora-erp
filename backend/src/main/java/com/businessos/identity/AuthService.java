package com.businessos.identity;

import com.businessos.branch.BranchAuthorizationService;
import com.businessos.branch.BranchEntity;
import com.businessos.branch.BranchRepository;
import com.businessos.common.AuthRateLimiter;
import com.businessos.common.BusinessException;
import com.businessos.common.IdentifierNormalizer;
import com.businessos.identity.AuthDtos.*;
import com.businessos.tenant.TenantContextService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuthService {

    private static final String INVALID_CREDENTIALS_MSG = "بيانات الدخول غير صحيحة";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String dummyBcryptHash;
    private final JwtService jwtService;
    private final TokenIssuer tokenIssuer;
    private final RefreshTokenRepository refreshTokenRepository;
    private final AuthSessionLookupRepository sessionLookupRepository;
    private final TenantContextService tenantContextService;
    private final BranchRepository branchRepository;
    private final BranchAuthorizationService branchAuthorizationService;
    private final AuthRateLimiter rateLimiter;
    private final TransactionTemplate txTemplate;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService,
                       TokenIssuer tokenIssuer,
                       RefreshTokenRepository refreshTokenRepository,
                       AuthSessionLookupRepository sessionLookupRepository,
                       TenantContextService tenantContextService,
                       BranchRepository branchRepository,
                       BranchAuthorizationService branchAuthorizationService,
                       AuthRateLimiter rateLimiter,
                       PlatformTransactionManager txManager) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.dummyBcryptHash = passwordEncoder.encode("BusinessOS_Dummy_Timing_Secret_2026!");
        this.jwtService = jwtService;
        this.tokenIssuer = tokenIssuer;
        this.refreshTokenRepository = refreshTokenRepository;
        this.sessionLookupRepository = sessionLookupRepository;
        this.tenantContextService = tenantContextService;
        this.branchRepository = branchRepository;
        this.branchAuthorizationService = branchAuthorizationService;
        this.rateLimiter = rateLimiter;
        this.txTemplate = new TransactionTemplate(txManager);
    }

    public AuthResponse register(RegisterRequest request, String clientKey) {
        rateLimiter.checkAllowed("reg:" + clientKey);

        String email = IdentifierNormalizer.normalizeEmail(request.email());
        String phone = IdentifierNormalizer.normalizePhone(request.phone());
        String fullName = request.fullName().trim();

        if (email == null && phone == null) {
            throw BusinessException.badRequest(
                    "IDENTIFIER_REQUIRED",
                    "يجب إدخال البريد الإلكتروني أو رقم الهاتف على الأقل");
        }

        if (email != null && userRepository.existsByEmailIgnoreCase(email)) {
            throw BusinessException.conflict("DUPLICATE_ACCOUNT", "البريد الإلكتروني أو رقم الهاتف مسجل مسبقاً");
        }
        if (phone != null && userRepository.existsByPhone(phone)) {
            throw BusinessException.conflict("DUPLICATE_ACCOUNT", "البريد الإلكتروني أو رقم الهاتف مسجل مسبقاً");
        }

        UserEntity user = new UserEntity();
        user.setEmail(email);
        user.setPhone(phone);
        user.setFullName(fullName);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setActive(true);

        UserEntity saved;
        try {
            saved = userRepository.save(user);
        } catch (DataIntegrityViolationException ex) {
            throw BusinessException.conflict("DUPLICATE_ACCOUNT", "البريد الإلكتروني أو رقم الهاتف مسجل مسبقاً");
        }

        String selectionToken = jwtService.generateTenantSelectionToken(saved.getId());
        return new AuthResponse(
                true,
                null,
                null,
                selectionToken,
                jwtService.getAccessExpirationSeconds(),
                toUserSummary(saved),
                null,
                List.of(),
                List.of()
        );
    }

    public AuthResponse login(LoginRequest request, String clientKey) {
        String rawIdentifier = request.identifier().trim();
        rateLimiter.checkAllowed("login:" + clientKey + ":" + rawIdentifier.toLowerCase());

        Optional<UserEntity> userOpt = IdentifierNormalizer.looksLikeEmail(rawIdentifier)
                ? Optional.ofNullable(IdentifierNormalizer.normalizeEmail(rawIdentifier))
                        .flatMap(userRepository::findByEmailIgnoreCase)
                : Optional.ofNullable(IdentifierNormalizer.normalizePhone(rawIdentifier))
                        .flatMap(userRepository::findByPhone);

        if (userOpt.isEmpty()) {
            // Constant-time mitigation against account enumeration
            passwordEncoder.matches(request.password(), dummyBcryptHash);
            throw BusinessException.unauthorized("INVALID_CREDENTIALS", INVALID_CREDENTIALS_MSG);
        }

        UserEntity user = userOpt.get();
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash()) || !user.isActive()) {
            throw BusinessException.unauthorized("INVALID_CREDENTIALS", INVALID_CREDENTIALS_MSG);
        }

        List<TenantMembershipSummary> allMemberships = listMemberships(user.getId());
        List<TenantMembershipSummary> operationalMemberships = allMemberships.stream()
                .filter(m -> m.active() && m.status().isOperational())
                .toList();

        if (operationalMemberships.size() == 1) {
            return issueSessionForTenant(user, operationalMemberships.get(0).tenantId(), allMemberships);
        }

        String selectionToken = jwtService.generateTenantSelectionToken(user.getId());
        return new AuthResponse(
                true,
                null,
                null,
                selectionToken,
                jwtService.getAccessExpirationSeconds(),
                toUserSummary(user),
                null,
                allMemberships,
                List.of()
        );
    }

    public List<TenantMembershipSummary> listUserTenants(UUID userId) {
        return listMemberships(userId);
    }

    public AuthResponse selectTenant(UUID userId, UUID tenantId, String clientKey) {
        rateLimiter.checkAllowed("select:" + clientKey + ":" + userId);

        UserEntity user = userRepository.findById(userId)
                .filter(UserEntity::isActive)
                .orElseThrow(() -> BusinessException.unauthorized("USER_INACTIVE", "الحساب غير نشط"));

        var session = sessionLookupRepository.findSessionMembership(userId, tenantId)
                .filter(AuthSessionLookupRepository.SessionMembershipView::membershipActive)
                .orElseThrow(() -> BusinessException.forbidden(
                        "TENANT_MEMBERSHIP_REQUIRED",
                        "ليس لديك عضوية نشطة في هذه المنشأة"));

        if (!session.tenantStatus().isOperational()) {
            throw BusinessException.forbidden(
                    "TENANT_SUSPENDED",
                    "هذه المنشأة معلقة أو مؤرشفة ولا يمكن تسجيل الدخول إليها");
        }

        return issueSessionForTenant(user, tenantId, listMemberships(userId));
    }

    public AuthResponse refresh(String rawRefreshToken, String clientKey) {
        rateLimiter.checkAllowed("refresh:" + clientKey);

        String hash = IdentifierNormalizer.sha256Hex(rawRefreshToken.trim());
        var tokenView = sessionLookupRepository.findRefreshTokenByHash(hash)
                .orElseThrow(() -> BusinessException.unauthorized(
                        "INVALID_REFRESH_TOKEN", "رمز التحديث غير صالح"));

        if (tokenView.revokedAt() != null) {
            // Token reuse detected: revoke entire active family for this user + tenant
            txTemplate.executeWithoutResult(status -> {
                tenantContextService.applyContext(tokenView.tenantId());
                refreshTokenRepository.revokeAllActiveForUserAndTenant(
                        tokenView.userId(), tokenView.tenantId(), Instant.now());
            });
            throw BusinessException.unauthorized("REFRESH_TOKEN_REUSED", "تم إبطال الجلسة لأسباب أمنية، يرجى إعادة تسجيل الدخول");
        }

        if (tokenView.expiresAt().isBefore(Instant.now())) {
            throw BusinessException.unauthorized("REFRESH_TOKEN_EXPIRED", "انتهت صلاحية الجلسة، يرجى إعادة تسجيل الدخول");
        }

        var session = sessionLookupRepository.findSessionMembership(tokenView.userId(), tokenView.tenantId())
                .orElseThrow(() -> BusinessException.unauthorized("SESSION_INVALID", "الجلسة غير صالحة"));

        if (!session.userActive() || !session.membershipActive()) {
            throw BusinessException.unauthorized("MEMBERSHIP_INACTIVE", "تم إيقاف الحساب أو العضوية");
        }
        if (!session.tenantStatus().isOperational()) {
            throw BusinessException.forbidden("TENANT_SUSPENDED", "تم تعليق المنشأة ولا يمكن تجديد الجلسة");
        }

        UserEntity user = userRepository.findById(tokenView.userId())
                .orElseThrow(() -> BusinessException.unauthorized("USER_NOT_FOUND", "الحساب غير موجود"));

        List<TenantMembershipSummary> allMemberships = listMemberships(user.getId());

        return txTemplate.execute(status -> {
            tenantContextService.applyContext(tokenView.tenantId());

            TokenIssuer.IssuedTokenPair pair = tokenIssuer.issueTenantTokens(
                    user.getId(), tokenView.tenantId(), session.membershipId(), session.role());

            RefreshTokenEntity stored = refreshTokenRepository.findById(tokenView.id())
                    .orElseThrow(() -> BusinessException.unauthorized("INVALID_REFRESH_TOKEN", "رمز التحديث غير صالح"));
            stored.setRevokedAt(Instant.now());
            stored.setReplacedById(pair.refreshTokenId());
            refreshTokenRepository.save(stored);

            TenantMembershipSummary activeTenant = allMemberships.stream()
                    .filter(m -> m.tenantId().equals(tokenView.tenantId()))
                    .findFirst()
                    .orElse(null);

            List<BranchSummary> branches = loadAccessibleBranches(
                    new AuthenticatedUser(user.getId(), tokenView.tenantId(), session.membershipId(), session.role(), JwtTokenType.ACCESS));

            return new AuthResponse(
                    false,
                    pair.accessToken(),
                    pair.refreshToken(),
                    null,
                    pair.expiresInSeconds(),
                    toUserSummary(user),
                    activeTenant,
                    allMemberships,
                    branches
            );
        });
    }

    public void logout(AuthenticatedUser user, String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            if (user.hasTenantAccess()) {
                txTemplate.executeWithoutResult(status -> {
                    tenantContextService.applyContext(user.tenantId());
                    refreshTokenRepository.revokeAllActiveForUserAndTenant(
                            user.userId(), user.tenantId(), Instant.now());
                });
            }
            return;
        }

        String hash = IdentifierNormalizer.sha256Hex(rawRefreshToken.trim());
        sessionLookupRepository.findRefreshTokenByHash(hash).ifPresent(rt -> {
            if (rt.userId().equals(user.userId()) && rt.revokedAt() == null) {
                txTemplate.executeWithoutResult(status -> {
                    tenantContextService.applyContext(rt.tenantId());
                    refreshTokenRepository.findById(rt.id()).ifPresent(entity -> {
                        entity.setRevokedAt(Instant.now());
                        refreshTokenRepository.save(entity);
                    });
                });
            }
        });
    }

    public MeResponse me(AuthenticatedUser principal) {
        UserEntity user = userRepository.findById(principal.userId())
                .orElseThrow(() -> BusinessException.unauthorized("USER_NOT_FOUND", "الحساب غير موجود"));

        List<TenantMembershipSummary> tenants = listMemberships(principal.userId());

        if (!principal.hasTenantAccess()) {
            return new MeResponse(toUserSummary(user), null, tenants, List.of());
        }

        TenantMembershipSummary activeTenant = tenants.stream()
                .filter(t -> t.tenantId().equals(principal.tenantId()))
                .findFirst()
                .orElse(null);

        List<BranchSummary> branches = txTemplate.execute(status -> {
            tenantContextService.applyContext(principal.tenantId());
            return loadAccessibleBranches(principal);
        });

        return new MeResponse(toUserSummary(user), activeTenant, tenants, branches);
    }

    public UserSummary updateProfile(UUID userId, UpdateProfileRequest request) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.unauthorized("USER_NOT_FOUND", "الحساب غير موجود"));
        user.setFullName(request.fullName().trim());
        return toUserSummary(userRepository.save(user));
    }

    public void changePassword(UUID userId, ChangePasswordRequest request) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> BusinessException.unauthorized("USER_NOT_FOUND", "الحساب غير موجود"));
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw BusinessException.badRequest("INVALID_CURRENT_PASSWORD", "كلمة المرور الحالية غير صحيحة");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        userRepository.save(user);
    }

    private AuthResponse issueSessionForTenant(UserEntity user,
                                               UUID tenantId,
                                               List<TenantMembershipSummary> allMemberships) {
        return txTemplate.execute(status -> {
            tenantContextService.applyContext(tenantId);

            TenantMembershipSummary activeTenant = allMemberships.stream()
                    .filter(m -> m.tenantId().equals(tenantId))
                    .findFirst()
                    .orElseThrow(() -> BusinessException.forbidden("TENANT_MEMBERSHIP_REQUIRED", "العضوية غير متاحة"));

            TokenIssuer.IssuedTokenPair pair = tokenIssuer.issueTenantTokens(
                    user.getId(), tenantId, activeTenant.membershipId(), activeTenant.role());

            AuthenticatedUser principal = new AuthenticatedUser(
                    user.getId(), tenantId, activeTenant.membershipId(), activeTenant.role(), JwtTokenType.ACCESS);

            List<BranchSummary> branches = loadAccessibleBranches(principal);

            return new AuthResponse(
                    false,
                    pair.accessToken(),
                    pair.refreshToken(),
                    null,
                    pair.expiresInSeconds(),
                    toUserSummary(user),
                    activeTenant,
                    allMemberships,
                    branches
            );
        });
    }

    private List<TenantMembershipSummary> listMemberships(UUID userId) {
        return sessionLookupRepository.listUserMemberships(userId).stream()
                .map(v -> new TenantMembershipSummary(
                        v.membershipId(),
                        v.tenantId(),
                        v.businessNameAr(),
                        v.businessNameEn(),
                        v.currency(),
                        v.tenantStatus(),
                        v.role(),
                        v.defaultBranchId(),
                        v.membershipActive()
                ))
                .toList();
    }

    private List<BranchSummary> loadAccessibleBranches(AuthenticatedUser principal) {
        List<UUID> allowedIds = branchAuthorizationService.getAccessibleActiveBranchIds(principal);
        if (allowedIds.isEmpty()) {
            return List.of();
        }
        return branchRepository.findAllByTenantIdAndActiveTrueOrderByMainBranchDescCreatedAtAsc(principal.tenantId())
                .stream()
                .filter(b -> allowedIds.contains(b.getId()))
                .map(this::toBranchSummary)
                .toList();
    }

    private BranchSummary toBranchSummary(BranchEntity b) {
        return new BranchSummary(b.getId(), b.getCode(), b.getNameAr(), b.getNameEn(), b.isMainBranch(), b.isActive());
    }

    private UserSummary toUserSummary(UserEntity u) {
        return new UserSummary(u.getId(), u.getFullName(), u.getEmail(), u.getPhone());
    }
}
