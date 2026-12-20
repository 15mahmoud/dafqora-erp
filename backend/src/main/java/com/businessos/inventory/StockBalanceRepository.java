package com.businessos.inventory;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StockBalanceRepository extends JpaRepository<StockBalanceEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT sb FROM StockBalanceEntity sb WHERE sb.tenantId = :tenantId AND sb.branchId = :branchId AND sb.productId = :productId")
    Optional<StockBalanceEntity> findLocked(@Param("tenantId") UUID tenantId,
                                            @Param("branchId") UUID branchId,
                                            @Param("productId") UUID productId);

    Optional<StockBalanceEntity> findByTenantIdAndBranchIdAndProductId(UUID tenantId, UUID branchId, UUID productId);

    List<StockBalanceEntity> findAllByTenantIdAndBranchIdIn(UUID tenantId, List<UUID> branchIds);
}
