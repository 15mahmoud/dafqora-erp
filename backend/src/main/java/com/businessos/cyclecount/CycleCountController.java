package com.businessos.cyclecount;

import com.businessos.common.ApiResponse;
import static com.businessos.cyclecount.CycleCountDtos.*;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/inventory/cycle-counts")
class CycleCountController {
    private final CycleCountService service;
    CycleCountController(CycleCountService service){this.service=service;}
    @GetMapping
    ApiResponse<List<Count>> list(@RequestParam UUID branchId,@RequestParam(defaultValue="30") int limit){
        return ApiResponse.ok(service.list(branchId,limit));
    }
    @GetMapping("/{id}")
    ApiResponse<Count> get(@PathVariable UUID id){return ApiResponse.ok(service.get(id));}
    @PostMapping
    ApiResponse<Count> start(@RequestHeader(value="X-Idempotency-Key",required=false) String key,@Valid @RequestBody Start request){
        return ApiResponse.ok(service.start(request,key));
    }
    @PostMapping("/{id}/submit")
    ApiResponse<Count> submit(@PathVariable UUID id,@Valid @RequestBody Submit request){return ApiResponse.ok(service.submit(id,request));}
    @PostMapping("/{id}/approve")
    ApiResponse<Count> approve(@PathVariable UUID id){return ApiResponse.ok(service.approve(id));}
    @PostMapping("/{id}/reject")
    ApiResponse<Count> reject(@PathVariable UUID id,@Valid @RequestBody Reject request){return ApiResponse.ok(service.reject(id,request.reason()));}
}
