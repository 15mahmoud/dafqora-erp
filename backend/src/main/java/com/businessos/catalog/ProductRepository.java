package com.businessos.catalog;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;
import java.util.UUID;

public interface ProductRepository extends JpaRepository<ProductEntity, UUID>, JpaSpecificationExecutor<ProductEntity> {

    Optional<ProductEntity> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<ProductEntity> findByTenantIdAndBarcode(UUID tenantId, String barcode);

    boolean existsByTenantIdAndSkuIgnoreCase(UUID tenantId, String sku);

    boolean existsByTenantIdAndBarcode(UUID tenantId, String barcode);
}
