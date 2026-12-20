package com.businessos.identity;

import com.businessos.common.ApiResponse;
import com.businessos.identity.MembershipDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/memberships")
@Tag(name = "Memberships", description = "Tenant employee roles & branch access management")
public class MembershipController {

    private final MembershipService membershipService;

    public MembershipController(MembershipService membershipService) {
        this.membershipService = membershipService;
    }

    @GetMapping
    @Operation(summary = "List tenant memberships and branch permissions")
    public ApiResponse<List<MembershipResponse>> listMemberships() {
        return ApiResponse.ok(membershipService.listMemberships());
    }

    @PostMapping
    @Operation(summary = "Add an employee membership to the tenant (Owner only)")
    public ResponseEntity<ApiResponse<MembershipResponse>> addMember(
            @Valid @RequestBody CreateMembershipRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(membershipService.addMember(request)));
    }

    @PutMapping("/{membershipId}")
    @Operation(summary = "Update employee role and branch access (Owner only)")
    public ApiResponse<MembershipResponse> updateMembership(
            @PathVariable UUID membershipId,
            @Valid @RequestBody UpdateMembershipRequest request) {
        return ApiResponse.ok(membershipService.updateMembership(membershipId, request));
    }

    @PatchMapping("/{membershipId}/status")
    @Operation(summary = "Activate or deactivate an employee membership (Owner only)")
    public ApiResponse<MembershipResponse> updateStatus(
            @PathVariable UUID membershipId,
            @Valid @RequestBody ToggleMembershipStatusRequest request) {
        return ApiResponse.ok(membershipService.updateMembershipStatus(membershipId, request.active()));
    }
}
