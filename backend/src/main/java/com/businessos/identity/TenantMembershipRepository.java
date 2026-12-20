package com.businessos.identity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TenantMembershipRepository extends JpaRepository<TenantMembershipEntity, UUID> {

    List<TenantMembershipEntity> findAllByTenantIdOrderByCreatedAtAsc(UUID tenantId);

    Optional<TenantMembershipEntity> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<TenantMembershipEntity> findByTenantIdAndUserId(UUID tenantId, UUID userId);

    boolean existsByTenantIdAndUserId(UUID tenantId, UUID userId);

    long countByTenantIdAndRoleAndActiveTrue(UUID tenantId, TenantRole role);
}
