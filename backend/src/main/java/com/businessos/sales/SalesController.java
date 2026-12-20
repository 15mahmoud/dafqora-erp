package com.businessos.sales;

import com.businessos.common.ApiResponse;
import com.businessos.sales.SalesDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/sales")
public class SalesController {
    private final SalesService service;

    public SalesController(SalesService service) { this.service = service; }

    @GetMapping("/customers")
    public ApiResponse<List<Customer>> customers(@RequestParam(required = false) String query) {
        return ApiResponse.ok(service.customers(query));
    }

    @PostMapping("/customers")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Customer> customer(@Valid @RequestBody CreateCustomer request) {
        return ApiResponse.ok(service.createCustomer(request));
    }

    @GetMapping("/products/{productId}/packaging")
    public ApiResponse<Packaging> packaging(@PathVariable UUID productId) {
        return ApiResponse.ok(service.packaging(productId));
    }

    @PutMapping("/products/{productId}/packaging")
    public ApiResponse<Packaging> packaging(@PathVariable UUID productId, @Valid @RequestBody SetPackaging request) {
        return ApiResponse.ok(service.setPackaging(productId, request));
    }

    @GetMapping("/customers/{customerId}/prices/{productId}")
    public ApiResponse<CustomerPrice> customerPrice(@PathVariable UUID customerId, @PathVariable UUID productId) {
        return ApiResponse.ok(service.customerPrice(customerId, productId));
    }

    @PutMapping("/customers/{customerId}/prices/{productId}")
    public ApiResponse<CustomerPrice> customerPrice(@PathVariable UUID customerId, @PathVariable UUID productId,
                                                    @Valid @RequestBody SetCustomerPrice request) {
        return ApiResponse.ok(service.setCustomerPrice(customerId, productId, request));
    }

    @GetMapping("/customers/{customerId}/credit")
    public ApiResponse<Credit> credit(@PathVariable UUID customerId, @RequestParam UUID branchId) {
        return ApiResponse.ok(service.credit(customerId, branchId));
    }

    @PutMapping("/customers/{customerId}/credit")
    public ApiResponse<Credit> credit(@PathVariable UUID customerId, @RequestParam UUID branchId,
                                       @Valid @RequestBody SetCreditLimit request) {
        return ApiResponse.ok(service.setCredit(customerId, branchId, request));
    }

    @GetMapping
    public ApiResponse<List<Sale>> sales(@RequestParam UUID branchId) {
        return ApiResponse.ok(service.sales(branchId));
    }

    @GetMapping("/{id}")
    public ApiResponse<Sale> get(@PathVariable UUID id) {
        return ApiResponse.ok(service.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Sale> create(@Valid @RequestBody NewSale request,
                                    @RequestHeader(value = "X-Idempotency-Key", required = false) String key) {
        return ApiResponse.ok(service.create(request, key));
    }

    @PostMapping("/{id}/payments")
    public ApiResponse<Sale> payment(@PathVariable UUID id, @Valid @RequestBody NewPayment request,
                                     @RequestHeader(value = "X-Idempotency-Key", required = false) String key) {
        return ApiResponse.ok(service.payment(id, request, key));
    }

    @PostMapping("/{id}/deliveries")
    public ApiResponse<Sale> deliver(@PathVariable UUID id, @Valid @RequestBody NewDelivery request,
                                     @RequestHeader(value = "X-Idempotency-Key", required = false) String key) {
        return ApiResponse.ok(service.deliver(id, request, key));
    }

    @PostMapping("/{id}/returns")
    public ApiResponse<Sale> salesReturn(@PathVariable UUID id, @Valid @RequestBody NewReturn request,
                                         @RequestHeader(value = "X-Idempotency-Key", required = false) String key) {
        return ApiResponse.ok(service.salesReturn(id, request, key));
    }
}
