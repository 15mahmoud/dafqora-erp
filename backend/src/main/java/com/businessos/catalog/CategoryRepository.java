package com.businessos.catalog;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CategoryRepository extends JpaRepository<CategoryEntity, UUID> {

    List<CategoryEntity> findAllByTenantIdOrderByNameArAsc(UUID tenantId);

    List<CategoryEntity> findAllByTenantIdAndActiveTrueOrderByNameArAsc(UUID tenantId);

    Optional<CategoryEntity> findByIdAndTenantId(UUID id, UUID tenantId);

    boolean existsByTenantIdAndNameArIgnoreCase(UUID tenantId, String nameAr);
}
