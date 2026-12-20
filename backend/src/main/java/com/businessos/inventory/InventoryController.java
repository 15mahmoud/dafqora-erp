package com.businessos.inventory;

import com.businessos.common.ApiResponse;
import com.businessos.common.PageResponse;
import com.businessos.inventory.InventoryDtos.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/inventory")
@Tag(name = "Inventory", description = "Branch-specific stock balances, WAC costing, movements & transfers")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @GetMapping("/balances")
    @Operation(summary = "List branch stock balances and WAC valuation")
    public ApiResponse<List<StockBalanceResponse>> listBalances(
            @RequestParam(required = false) UUID branchId,
            @RequestParam(defaultValue = "false") boolean lowStockOnly,
            @RequestParam(required = false) String query) {
        return ApiResponse.ok(inventoryService.listBalances(branchId, lowStockOnly, query));
    }

    @GetMapping("/movements")
    @Operation(summary = "List append-only stock movement ledger")
    public ApiResponse<PageResponse<StockMovementResponse>> listMovements(
            @RequestParam(required = false) UUID branchId,
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) StockMovementType movementType,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(inventoryService.listMovements(branchId, productId, movementType, page, size));
    }

    @PostMapping("/receipt")
    @Operation(summary = "Record manual stock receipt and update branch WAC")
    public ApiResponse<StockMovementResponse> receipt(
            @Valid @RequestBody StockReceiptRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(inventoryService.recordManualReceipt(request, idempotencyKey));
    }

    @PostMapping("/issue")
    @Operation(summary = "Record stock issue or spoilage")
    public ApiResponse<StockMovementResponse> issue(
            @Valid @RequestBody StockIssueRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(inventoryService.recordManualIssue(request, idempotencyKey));
    }

    @PostMapping("/adjustment")
    @Operation(summary = "Adjust stock balance to physical count")
    public ApiResponse<StockMovementResponse> adjustment(
            @Valid @RequestBody StockAdjustmentRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(inventoryService.adjustStock(request, idempotencyKey));
    }

    @PostMapping("/transfer")
    @Operation(summary = "Transfer stock atomically between two authorized branches")
    public ApiResponse<TransferResultResponse> transfer(
            @Valid @RequestBody StockTransferRequest request,
            @RequestHeader(value = "X-Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(inventoryService.transferStock(request, idempotencyKey));
    }
}
