package com.businessos.tenant;

import com.businessos.common.ApiResponse;
import com.businessos.identity.AuthDtos.AuthResponse;
import com.businessos.tenant.TenantDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/tenants")
@Tag(name = "Tenants", description = "Tenant onboarding and business profile management")
public class TenantController {

    private final TenantService tenantService;

    public TenantController(TenantService tenantService) {
        this.tenantService = tenantService;
    }

    @PostMapping
    @Operation(summary = "Create a new business tenant with an initial main branch")
    public ResponseEntity<ApiResponse<AuthResponse>> createTenant(@Valid @RequestBody CreateTenantRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(tenantService.createTenant(request)));
    }

    @GetMapping("/current")
    @Operation(summary = "Get active tenant business profile")
    public ApiResponse<TenantResponse> getCurrentTenant() {
        return ApiResponse.ok(tenantService.getCurrentTenant());
    }

    @PutMapping("/current")
    @Operation(summary = "Update active tenant business profile (Owner only)")
    public ApiResponse<TenantResponse> updateCurrentTenant(@Valid @RequestBody UpdateTenantRequest request) {
        return ApiResponse.ok(tenantService.updateCurrentTenant(request));
    }
}
