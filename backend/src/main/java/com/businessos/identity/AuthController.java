package com.businessos.identity;

import com.businessos.common.ApiResponse;
import com.businessos.identity.AuthDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Registration, login, JWT tokens, tenant selection & refresh")
public class AuthController {

    private final AuthService authService;
    private final SessionContext sessionContext;

    public AuthController(AuthService authService, SessionContext sessionContext) {
        this.authService = authService;
        this.sessionContext = sessionContext;
    }

    @PostMapping("/register")
    @Operation(summary = "Register a global user account")
    public ResponseEntity<ApiResponse<AuthResponse>> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpRequest) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(authService.register(request, extractClientIp(httpRequest))));
    }

    @PostMapping("/login")
    @Operation(summary = "Login using email or phone")
    public ApiResponse<AuthResponse> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest) {
        return ApiResponse.ok(authService.login(request, extractClientIp(httpRequest)));
    }

    @GetMapping("/tenants")
    @Operation(summary = "List tenants accessible to the authenticated user")
    public ApiResponse<List<TenantMembershipSummary>> listTenants() {
        AuthenticatedUser user = sessionContext.requireAuthenticatedUser();
        return ApiResponse.ok(authService.listUserTenants(user.userId()));
    }

    @PostMapping("/select-tenant")
    @Operation(summary = "Select or switch active tenant and obtain tenant-scoped JWT")
    public ApiResponse<AuthResponse> selectTenant(
            @Valid @RequestBody SelectTenantRequest request,
            HttpServletRequest httpRequest) {
        AuthenticatedUser user = sessionContext.requireAuthenticatedUser();
        return ApiResponse.ok(authService.selectTenant(user.userId(), request.tenantId(), extractClientIp(httpRequest)));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate refresh token and issue a fresh access token")
    public ApiResponse<AuthResponse> refresh(
            @Valid @RequestBody RefreshRequest request,
            HttpServletRequest httpRequest) {
        return ApiResponse.ok(authService.refresh(request.refreshToken(), extractClientIp(httpRequest)));
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke refresh token(s)")
    public ApiResponse<Void> logout(@RequestBody(required = false) LogoutRequest request) {
        AuthenticatedUser user = sessionContext.requireAuthenticatedUser();
        authService.logout(user, request != null ? request.refreshToken() : null);
        return ApiResponse.okMessage();
    }

    @GetMapping("/me")
    @Operation(summary = "Retrieve authenticated user profile, active tenant, and accessible branches")
    public ApiResponse<MeResponse> me() {
        AuthenticatedUser user = sessionContext.requireAuthenticatedUser();
        return ApiResponse.ok(authService.me(user));
    }

    @PutMapping("/profile")
    @Operation(summary = "Update authenticated user profile")
    public ApiResponse<UserSummary> updateProfile(@Valid @RequestBody UpdateProfileRequest request) {
        AuthenticatedUser user = sessionContext.requireAuthenticatedUser();
        return ApiResponse.ok(authService.updateProfile(user.userId(), request));
    }

    @PostMapping("/change-password")
    @Operation(summary = "Change authenticated user password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        AuthenticatedUser user = sessionContext.requireAuthenticatedUser();
        authService.changePassword(user.userId(), request);
        return ApiResponse.okMessage();
    }

    private String extractClientIp(HttpServletRequest request) {
        // Do not trust caller-supplied forwarding headers. The public edge applies
        // its own per-client limit before forwarding to this private service.
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }
}
