package com.businessos.purchasing;

import com.businessos.common.ApiResponse;
import com.businessos.purchasing.PurchaseDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class PurchaseController {
    private final PurchaseService purchases;

    public PurchaseController(PurchaseService purchases) {
        this.purchases = purchases;
    }

    @GetMapping("/suppliers")
    public ApiResponse<List<Supplier>> listSuppliers(@RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "100") int size) {
        return ApiResponse.ok(purchases.listSuppliers(page, size));
    }

    @PostMapping("/suppliers")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Supplier> createSupplier(@Valid @RequestBody CreateSupplier request) {
        return ApiResponse.ok(purchases.createSupplier(request));
    }

    @GetMapping("/purchases")
    public ApiResponse<List<PurchaseOrder>> listOrders(@RequestParam UUID branchId,
                                                         @RequestParam(defaultValue = "0") int page,
                                                         @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.ok(purchases.listOrders(branchId, page, size));
    }

    @GetMapping("/purchases/{id}")
    public ApiResponse<PurchaseOrder> getOrder(@PathVariable UUID id, @RequestParam UUID branchId) {
        return ApiResponse.ok(purchases.getOrder(id, branchId));
    }

    @PostMapping("/purchases")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<PurchaseOrder> createOrder(@Valid @RequestBody CreateOrder request) {
        return ApiResponse.ok(purchases.createOrder(request));
    }

    @PostMapping("/purchases/{id}/receipts")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<PurchaseOrder> receive(@PathVariable UUID id,
                                               @RequestHeader("X-Idempotency-Key") String requestKey,
                                               @Valid @RequestBody PostReceipt request) {
        return ApiResponse.ok(purchases.receive(id, requestKey, request));
    }
}
