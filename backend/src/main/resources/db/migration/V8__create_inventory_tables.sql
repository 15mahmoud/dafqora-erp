-- ============================================================
-- V8: Branch Inventory Balances & Append-Only Stock Movements
-- BusinessOS Stage 5
-- ============================================================

CREATE TABLE stock_balances (
    id                 UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id          UUID            NOT NULL,
    product_id         UUID            NOT NULL,
    quantity_on_hand   NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (quantity_on_hand >= 0),
    weighted_avg_cost  NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (weighted_avg_cost >= 0),
    updated_at         TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_stock_balances_tenant_branch_product UNIQUE (tenant_id, branch_id, product_id),
    CONSTRAINT fk_stock_balances_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_stock_balances_product
        FOREIGN KEY (tenant_id, product_id)
        REFERENCES products(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_stock_balances_tenant_branch ON stock_balances (tenant_id, branch_id);

-- ---------------------------------------------------------------------------

CREATE TABLE stock_movements (
    id              UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id       UUID            NOT NULL,
    product_id      UUID            NOT NULL,
    movement_type   VARCHAR(30)     NOT NULL
                        CHECK (movement_type IN (
                            'RECEIPT',
                            'ISSUE',
                            'ADJUSTMENT_IN',
                            'ADJUSTMENT_OUT',
                            'SALE',
                            'SALE_RETURN',
                            'PURCHASE_RETURN',
                            'TRANSFER_OUT',
                            'TRANSFER_IN',
                            'SPOILAGE'
                        )),
    quantity_delta  NUMERIC(19, 4)  NOT NULL CHECK (quantity_delta <> 0),
    unit_cost       NUMERIC(19, 4)  NOT NULL CHECK (unit_cost >= 0),
    total_cost      NUMERIC(19, 4)  NOT NULL,
    balance_after   NUMERIC(19, 4)  NOT NULL CHECK (balance_after >= 0),
    wac_after       NUMERIC(19, 4)  NOT NULL CHECK (wac_after >= 0),
    reference_type  VARCHAR(40)     NULL,
    reference_id    UUID            NULL,
    notes           TEXT            NULL,
    created_by      UUID            NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_stock_movements_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_stock_movements_product
        FOREIGN KEY (tenant_id, product_id)
        REFERENCES products(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_stock_movements_branch_product ON stock_movements (tenant_id, branch_id, product_id, created_at DESC);
CREATE INDEX idx_stock_movements_reference      ON stock_movements (tenant_id, reference_type, reference_id);

-- ---------------------------------------------------------------------------
-- Row-Level Security (stock_movements is strictly append-only: SELECT + INSERT)
-- ---------------------------------------------------------------------------

ALTER TABLE stock_balances  ENABLE ROW LEVEL SECURITY;
ALTER TABLE stock_balances  FORCE  ROW LEVEL SECURITY;

ALTER TABLE stock_movements ENABLE ROW LEVEL SECURITY;
ALTER TABLE stock_movements FORCE  ROW LEVEL SECURITY;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        EXECUTE 'CREATE POLICY stock_balances_restrict ON stock_balances AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY stock_balances_select   ON stock_balances AS PERMISSIVE FOR SELECT TO businessos_app USING (TRUE)';
        EXECUTE 'CREATE POLICY stock_balances_insert   ON stock_balances AS PERMISSIVE FOR INSERT TO businessos_app WITH CHECK (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY stock_balances_update   ON stock_balances AS PERMISSIVE FOR UPDATE TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY stock_movements_restrict ON stock_movements AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY stock_movements_select   ON stock_movements AS PERMISSIVE FOR SELECT TO businessos_app USING (TRUE)';
        EXECUTE 'CREATE POLICY stock_movements_insert   ON stock_movements AS PERMISSIVE FOR INSERT TO businessos_app WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON stock_balances, stock_movements TO businessos_app';
    END IF;
END;
$$;
