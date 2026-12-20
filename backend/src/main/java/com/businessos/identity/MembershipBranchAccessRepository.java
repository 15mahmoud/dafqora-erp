package com.businessos.identity;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MembershipBranchAccessRepository extends JpaRepository<MembershipBranchAccessEntity, UUID> {

    List<MembershipBranchAccessEntity> findAllByTenantIdAndMembershipId(UUID tenantId, UUID membershipId);

    boolean existsByTenantIdAndMembershipIdAndBranchId(UUID tenantId, UUID membershipId, UUID branchId);

    void deleteAllByTenantIdAndMembershipId(UUID tenantId, UUID membershipId);
}
