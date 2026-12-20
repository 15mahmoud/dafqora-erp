package com.businessos.branch;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BranchRepository extends JpaRepository<BranchEntity, UUID> {

    List<BranchEntity> findAllByTenantIdOrderByMainBranchDescCreatedAtAsc(UUID tenantId);

    List<BranchEntity> findAllByTenantIdAndActiveTrueOrderByMainBranchDescCreatedAtAsc(UUID tenantId);

    Optional<BranchEntity> findByIdAndTenantId(UUID id, UUID tenantId);

    boolean existsByTenantIdAndCodeIgnoreCase(UUID tenantId, String code);

    long countByTenantIdAndMainBranchTrueAndActiveTrue(UUID tenantId);
}
