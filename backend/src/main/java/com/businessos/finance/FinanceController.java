package com.businessos.finance;

import com.businessos.common.ApiResponse;
import com.businessos.finance.FinanceDtos.*;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance")
public class FinanceController {
    private final FinanceService finance;
    public FinanceController(FinanceService finance) { this.finance=finance; }

    @GetMapping("/reconciliations")
    public ApiResponse<Day> day(@RequestParam UUID branchId, @RequestParam LocalDate date) {
        return ApiResponse.ok(finance.day(branchId,date));
    }

    @GetMapping("/reconciliations/history")
    public ApiResponse<List<Event>> history(@RequestParam UUID branchId, @RequestParam LocalDate date,
                                           @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="50") int size) {
        return ApiResponse.ok(finance.history(branchId,date,page,size));
    }

    @PostMapping("/reconciliations")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Day> count(@Valid @RequestBody RecordCount input, @RequestHeader("X-Idempotency-Key") String key) {
        return ApiResponse.ok(finance.count(input,key));
    }

    @PostMapping("/reconciliations/reviews")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Day> review(@Valid @RequestBody Review input, @RequestHeader("X-Idempotency-Key") String key) {
        return ApiResponse.ok(finance.review(input,key));
    }

    @GetMapping("/supplier-payments")
    public ApiResponse<SupplierPayments> supplierPayments(@RequestParam UUID branchId, @RequestParam UUID supplierId,
                                                          @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="50") int size) {
        return ApiResponse.ok(finance.supplierPayments(branchId,supplierId,page,size));
    }

    @PostMapping("/supplier-payments")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Payment> pay(@Valid @RequestBody Pay input, @RequestHeader("X-Idempotency-Key") String key) {
        return ApiResponse.ok(finance.pay(input,key));
    }

    @PostMapping("/supplier-payments/{id}/reversals")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Payment> reverse(@PathVariable UUID id, @Valid @RequestBody Reverse input,
                                         @RequestHeader("X-Idempotency-Key") String key) {
        return ApiResponse.ok(finance.reverse(id,input,key));
    }
}
