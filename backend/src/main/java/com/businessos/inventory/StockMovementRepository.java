package com.businessos.inventory;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.UUID;

public interface StockMovementRepository
        extends JpaRepository<StockMovementEntity, UUID>, JpaSpecificationExecutor<StockMovementEntity> {
}
