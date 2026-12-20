package com.businessos.catalog;

import com.businessos.catalog.CatalogDtos.*;
import com.businessos.common.BusinessException;
import com.businessos.common.PageResponse;
import com.businessos.identity.AuthenticatedUser;
import com.businessos.identity.SessionContext;
import com.businessos.identity.TenantRole;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
public class CatalogService {

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final SessionContext sessionContext;

    public CatalogService(CategoryRepository categoryRepository,
                          ProductRepository productRepository,
                          SessionContext sessionContext) {
        this.categoryRepository = categoryRepository;
        this.productRepository = productRepository;
        this.sessionContext = sessionContext;
    }

    // -----------------------------------------------------------------------
    // Categories
    // -----------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<CategoryResponse> listCategories(boolean activeOnly) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        List<CategoryEntity> entities = activeOnly
                ? categoryRepository.findAllByTenantIdAndActiveTrueOrderByNameArAsc(session.tenantId())
                : categoryRepository.findAllByTenantIdOrderByNameArAsc(session.tenantId());
        return entities.stream().map(CategoryResponse::from).toList();
    }

    @Transactional
    public CategoryResponse createCategory(CategoryRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        String nameAr = request.nameAr().trim();
        if (categoryRepository.existsByTenantIdAndNameArIgnoreCase(session.tenantId(), nameAr)) {
            throw BusinessException.conflict("DUPLICATE_CATEGORY", "يوجد تصنيف بنفس الاسم بالفعل");
        }
        CategoryEntity category = new CategoryEntity();
        category.setTenantId(session.tenantId());
        category.setNameAr(nameAr);
        category.setNameEn(trimOrNull(request.nameEn()));
        category.setActive(true);
        return CategoryResponse.from(categoryRepository.save(category));
    }

    @Transactional
    public CategoryResponse updateCategory(UUID id, CategoryRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        CategoryEntity category = categoryRepository.findByIdAndTenantId(id, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("CATEGORY_NOT_FOUND", "التصنيف غير موجود"));
        String nameAr = request.nameAr().trim();
        if (!category.getNameAr().equalsIgnoreCase(nameAr)
                && categoryRepository.existsByTenantIdAndNameArIgnoreCase(session.tenantId(), nameAr)) {
            throw BusinessException.conflict("DUPLICATE_CATEGORY", "يوجد تصنيف بنفس الاسم بالفعل");
        }
        category.setNameAr(nameAr);
        category.setNameEn(trimOrNull(request.nameEn()));
        return CategoryResponse.from(categoryRepository.save(category));
    }

    @Transactional
    public CategoryResponse updateCategoryStatus(UUID id, boolean active) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER);
        CategoryEntity category = categoryRepository.findByIdAndTenantId(id, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("CATEGORY_NOT_FOUND", "التصنيف غير موجود"));
        category.setActive(active);
        return CategoryResponse.from(categoryRepository.save(category));
    }

    // -----------------------------------------------------------------------
    // Products
    // -----------------------------------------------------------------------

    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> listProducts(String query,
                                                      UUID categoryId,
                                                      Boolean activeOnly,
                                                      int page,
                                                      int size) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);

        Specification<ProductEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), session.tenantId()));

            if (categoryId != null) {
                predicates.add(cb.equal(root.get("categoryId"), categoryId));
            }
            if (Boolean.TRUE.equals(activeOnly)) {
                predicates.add(cb.isTrue(root.get("active")));
            }
            if (query != null && !query.isBlank()) {
                String pattern = "%" + query.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("nameAr")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("nameEn"), "")), pattern),
                        cb.like(cb.lower(root.get("sku")), pattern),
                        cb.like(cb.lower(cb.coalesce(root.get("barcode"), "")), pattern)
                ));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<ProductEntity> resultPage = productRepository.findAll(
                spec, PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.ASC, "nameAr")));

        Map<UUID, String> categoryNames = loadCategoryNameMap(session.tenantId());
        return PageResponse.from(resultPage, p -> toProductResponse(p, categoryNames));
    }

    @Transactional(readOnly = true)
    public ProductResponse getProduct(UUID id) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        ProductEntity p = productRepository.findByIdAndTenantId(id, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("PRODUCT_NOT_FOUND", "المنتج غير موجود"));
        return toProductResponse(p, loadCategoryNameMap(session.tenantId()));
    }

    @Transactional(readOnly = true)
    public ProductResponse lookupByBarcode(String barcode) {
        AuthenticatedUser session = sessionContext.requireTenantSession();
        if (barcode == null || barcode.isBlank()) {
            throw BusinessException.badRequest("BARCODE_REQUIRED", "يرجى إدخال الباركود");
        }
        ProductEntity p = productRepository.findByTenantIdAndBarcode(session.tenantId(), barcode.trim())
                .filter(ProductEntity::isActive)
                .orElseThrow(() -> BusinessException.notFound("PRODUCT_NOT_FOUND", "لا يوجد منتج نشط بهذا الباركود"));
        return toProductResponse(p, loadCategoryNameMap(session.tenantId()));
    }

    @Transactional
    public ProductResponse createProduct(ProductRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        UUID tenantId = session.tenantId();

        String sku = request.sku().trim().toUpperCase(Locale.ROOT);
        if (productRepository.existsByTenantIdAndSkuIgnoreCase(tenantId, sku)) {
            throw BusinessException.conflict("DUPLICATE_SKU", "كود الصنف (SKU) مسجل مسبقاً");
        }

        String barcode = trimOrNull(request.barcode());
        if (barcode != null && productRepository.existsByTenantIdAndBarcode(tenantId, barcode)) {
            throw BusinessException.conflict("DUPLICATE_BARCODE", "الباركود مسجل لمنتج آخر بالفعل");
        }

        validateCategoryIfPresent(tenantId, request.categoryId());

        ProductEntity p = new ProductEntity();
        p.setTenantId(tenantId);
        applyFields(p, request, sku, barcode);
        p.setActive(true);

        ProductEntity saved = productRepository.save(p);
        return toProductResponse(saved, loadCategoryNameMap(tenantId));
    }

    @Transactional
    public ProductBulkResult createProducts(List<ProductRequest> rows) {
        sessionContext.requireRoles(TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER,
                TenantRole.ROLE_INVENTORY_CLERK);
        Set<String> skus = new HashSet<>();
        Set<String> barcodes = new HashSet<>();
        for (ProductRequest row : rows) {
            if (!skus.add(row.sku().trim().toUpperCase(Locale.ROOT))) {
                throw BusinessException.conflict("DUPLICATE_SKU", "يوجد كود صنف مكرر في الملف");
            }
            String barcode = trimOrNull(row.barcode());
            if (barcode != null && !barcodes.add(barcode)) {
                throw BusinessException.conflict("DUPLICATE_BARCODE", "يوجد باركود مكرر في الملف");
            }
        }
        // Any exception rolls back the entire batch; database uniqueness remains authoritative.
        for (ProductRequest row : rows) createProduct(row);
        return new ProductBulkResult(rows.size());
    }

    @Transactional
    public ProductResponse updateProduct(UUID id, ProductRequest request) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER, TenantRole.ROLE_INVENTORY_CLERK);
        UUID tenantId = session.tenantId();

        ProductEntity p = productRepository.findByIdAndTenantId(id, tenantId)
                .orElseThrow(() -> BusinessException.notFound("PRODUCT_NOT_FOUND", "المنتج غير موجود"));

        String sku = request.sku().trim().toUpperCase(Locale.ROOT);
        if (!p.getSku().equalsIgnoreCase(sku) && productRepository.existsByTenantIdAndSkuIgnoreCase(tenantId, sku)) {
            throw BusinessException.conflict("DUPLICATE_SKU", "كود الصنف (SKU) مسجل مسبقاً");
        }

        String barcode = trimOrNull(request.barcode());
        if (barcode != null && !barcode.equals(p.getBarcode())
                && productRepository.existsByTenantIdAndBarcode(tenantId, barcode)) {
            throw BusinessException.conflict("DUPLICATE_BARCODE", "الباركود مسجل لمنتج آخر بالفعل");
        }

        validateCategoryIfPresent(tenantId, request.categoryId());
        applyFields(p, request, sku, barcode);

        ProductEntity saved = productRepository.save(p);
        return toProductResponse(saved, loadCategoryNameMap(tenantId));
    }

    @Transactional
    public ProductResponse updateProductStatus(UUID id, boolean active) {
        AuthenticatedUser session = sessionContext.requireRoles(
                TenantRole.ROLE_OWNER, TenantRole.ROLE_BRANCH_MANAGER);
        ProductEntity p = productRepository.findByIdAndTenantId(id, session.tenantId())
                .orElseThrow(() -> BusinessException.notFound("PRODUCT_NOT_FOUND", "المنتج غير موجود"));
        p.setActive(active);
        ProductEntity saved = productRepository.save(p);
        return toProductResponse(saved, loadCategoryNameMap(session.tenantId()));
    }

    private void validateCategoryIfPresent(UUID tenantId, UUID categoryId) {
        if (categoryId != null) {
            categoryRepository.findByIdAndTenantId(categoryId, tenantId)
                    .orElseThrow(() -> BusinessException.notFound("CATEGORY_NOT_FOUND", "التصنيف غير موجود"));
        }
    }

    private void applyFields(ProductEntity p, ProductRequest request, String sku, String barcode) {
        p.setCategoryId(request.categoryId());
        p.setSku(sku);
        p.setBarcode(barcode);
        p.setNameAr(request.nameAr().trim());
        p.setNameEn(trimOrNull(request.nameEn()));
        p.setUnitOfMeasure(request.unitOfMeasure());
        p.setAllowDecimalQty(request.allowDecimalQty() != null
                ? request.allowDecimalQty()
                : request.unitOfMeasure().isDecimalByDefault());
        p.setDefaultCostPrice(request.defaultCostPrice());
        p.setSellingPrice(request.sellingPrice());
        p.setTaxRate(request.taxRate() != null ? request.taxRate() : BigDecimal.ZERO);
        p.setTaxInclusive(Boolean.TRUE.equals(request.taxInclusive()));
        p.setMinStockThreshold(request.minStockThreshold() != null ? request.minStockThreshold() : BigDecimal.ZERO);
    }

    private Map<UUID, String> loadCategoryNameMap(UUID tenantId) {
        Map<UUID, String> map = new HashMap<>();
        for (CategoryEntity c : categoryRepository.findAllByTenantIdOrderByNameArAsc(tenantId)) {
            map.put(c.getId(), c.getNameAr());
        }
        return map;
    }

    private ProductResponse toProductResponse(ProductEntity p, Map<UUID, String> categoryNames) {
        return new ProductResponse(
                p.getId(),
                p.getCategoryId(),
                p.getCategoryId() != null ? categoryNames.get(p.getCategoryId()) : null,
                p.getSku(),
                p.getBarcode(),
                p.getNameAr(),
                p.getNameEn(),
                p.getUnitOfMeasure(),
                p.isAllowDecimalQty(),
                p.getDefaultCostPrice(),
                p.getSellingPrice(),
                p.getTaxRate(),
                p.isTaxInclusive(),
                p.getMinStockThreshold(),
                p.isActive(),
                p.getCreatedAt(),
                p.getUpdatedAt()
        );
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
