package com.businessos.catalog;

import com.businessos.catalog.CatalogDtos.*;
import com.businessos.common.ApiResponse;
import com.businessos.common.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products")
@Tag(name = "Products", description = "Product catalog, Arabic search, and barcode lookup")
public class ProductController {

    private final CatalogService catalogService;

    public ProductController(CatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping
    @Operation(summary = "List and search products with pagination")
    public ApiResponse<PageResponse<ProductResponse>> list(
            @RequestParam(required = false) String query,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) Boolean activeOnly,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(catalogService.listProducts(query, categoryId, activeOnly, page, size));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get product by ID")
    public ApiResponse<ProductResponse> getById(@PathVariable UUID id) {
        return ApiResponse.ok(catalogService.getProduct(id));
    }

    @GetMapping("/barcode/{barcode}")
    @Operation(summary = "Lookup active product by exact barcode")
    public ApiResponse<ProductResponse> getByBarcode(@PathVariable String barcode) {
        return ApiResponse.ok(catalogService.lookupByBarcode(barcode));
    }

    @PostMapping
    @Operation(summary = "Create a product")
    public ResponseEntity<ApiResponse<ProductResponse>> create(@Valid @RequestBody ProductRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(catalogService.createProduct(request)));
    }

    @PostMapping("/bulk")
    @Operation(summary = "Create a batch of products atomically")
    public ResponseEntity<ApiResponse<ProductBulkResult>> createBulk(@Valid @RequestBody ProductBulkRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(catalogService.createProducts(request.rows())));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Update a product")
    public ApiResponse<ProductResponse> update(
            @PathVariable UUID id,
            @Valid @RequestBody ProductRequest request) {
        return ApiResponse.ok(catalogService.updateProduct(id, request));
    }

    @PatchMapping("/{id}/status")
    @Operation(summary = "Activate or deactivate a product")
    public ApiResponse<ProductResponse> updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody StatusRequest request) {
        return ApiResponse.ok(catalogService.updateProductStatus(id, request.active()));
    }
}
