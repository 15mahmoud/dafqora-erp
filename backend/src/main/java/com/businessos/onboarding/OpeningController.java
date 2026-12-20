package com.businessos.onboarding;

import com.businessos.common.ApiResponse;
import com.businessos.onboarding.OpeningDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/opening-balances")
public class OpeningController {
    private final OpeningService service;
    private final OpeningReceiptService receipts;

    public OpeningController(OpeningService service, OpeningReceiptService receipts) {
        this.service = service;
        this.receipts = receipts;
    }

    @GetMapping
    public ApiResponse<Details> get(@RequestParam UUID branchId) {
        return ApiResponse.ok(service.get(branchId));
    }

    @PostMapping("/preview")
    public ApiResponse<Summary> preview(@Valid @RequestBody Request request) {
        return ApiResponse.ok(service.preview(request));
    }

    @PostMapping("/apply")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Summary> apply(@RequestHeader("X-Idempotency-Key") String key,
                                      @Valid @RequestBody Request request) {
        return ApiResponse.ok(service.apply(key, request));
    }
    @GetMapping("/{kind:receivables|payables}/{id}/payments")
    public ApiResponse<List<Payment>> history(@PathVariable String kind, @PathVariable UUID id,
                                               @RequestParam UUID branchId,
                                               @RequestParam(defaultValue = "0") int page) {
        return ApiResponse.ok(receipts.history(kind, id, branchId, page));
    }

    @PostMapping("/receivables/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Receipt> receive(@PathVariable UUID id, @RequestHeader("X-Idempotency-Key") String key,
                                        @Valid @RequestBody ReceiptRequest request) {
        return ApiResponse.ok(receipts.receive(id, key, request));
    }

}
