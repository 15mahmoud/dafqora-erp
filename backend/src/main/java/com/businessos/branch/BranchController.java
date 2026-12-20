package com.businessos.branch;

import com.businessos.branch.BranchDtos.*;
import com.businessos.common.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/branches")
@Tag(name = "Branches", description = "Branch management & main branch controls")
public class BranchController {

    private final BranchService branchService;

    public BranchController(BranchService branchService) {
        this.branchService = branchService;
    }

    @GetMapping
    @Operation(summary = "List branches accessible to the current user")
    public ApiResponse<List<BranchResponse>> listBranches() {
        return ApiResponse.ok(branchService.listBranches());
    }

    @GetMapping("/{branchId}")
    @Operation(summary = "Get branch details")
    public ApiResponse<BranchResponse> getBranch(@PathVariable UUID branchId) {
        return ApiResponse.ok(branchService.getBranch(branchId));
    }

    @PostMapping
    @Operation(summary = "Create a new branch (Owner only)")
    public ResponseEntity<ApiResponse<BranchResponse>> createBranch(@Valid @RequestBody CreateBranchRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(branchService.createBranch(request)));
    }

    @PutMapping("/{branchId}")
    @Operation(summary = "Update branch details (Owner only)")
    public ApiResponse<BranchResponse> updateBranch(
            @PathVariable UUID branchId,
            @Valid @RequestBody UpdateBranchRequest request) {
        return ApiResponse.ok(branchService.updateBranch(branchId, request));
    }

    @PatchMapping("/{branchId}/status")
    @Operation(summary = "Activate or deactivate a branch (Owner only)")
    public ApiResponse<BranchResponse> updateStatus(
            @PathVariable UUID branchId,
            @Valid @RequestBody ToggleBranchStatusRequest request) {
        return ApiResponse.ok(branchService.updateBranchStatus(branchId, request.active()));
    }
}
