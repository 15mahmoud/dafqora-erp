CREATE TABLE stock_cycle_counts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id UUID NOT NULL,
    count_date DATE NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED')),
    created_by UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    submitted_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    submitted_at TIMESTAMPTZ,
    reviewed_by UUID REFERENCES users(id) ON DELETE RESTRICT,
    reviewed_at TIMESTAMPTZ,
    review_note VARCHAR(500),
    UNIQUE (tenant_id, branch_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    CHECK ((submitted_at IS NULL) = (submitted_by IS NULL)),
    CHECK ((reviewed_at IS NULL) = (reviewed_by IS NULL)),
    CHECK (status NOT IN ('SUBMITTED','APPROVED') OR submitted_at IS NOT NULL),
    CHECK (status NOT IN ('APPROVED','REJECTED') OR reviewed_at IS NOT NULL)
);

CREATE TABLE stock_cycle_count_lines (
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    count_id UUID NOT NULL,
    product_id UUID NOT NULL,
    product_name VARCHAR(255) NOT NULL,
    expected_quantity NUMERIC(19,4) NOT NULL CHECK (expected_quantity >= 0),
    expected_movement_count BIGINT NOT NULL CHECK (expected_movement_count >= 0),
    actual_quantity NUMERIC(19,4) CHECK (actual_quantity >= 0),
    reason VARCHAR(500),
    movement_id UUID UNIQUE REFERENCES stock_movements(id) ON DELETE RESTRICT,
    PRIMARY KEY (tenant_id, branch_id, count_id, product_id),
    FOREIGN KEY (tenant_id, branch_id, count_id) REFERENCES stock_cycle_counts(tenant_id, branch_id, id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, id) ON DELETE RESTRICT,
    CHECK (actual_quantity IS NULL OR expected_quantity = actual_quantity OR nullif(trim(reason),'') IS NOT NULL)
);

CREATE INDEX idx_stock_cycle_counts_in_branch ON stock_cycle_counts (tenant_id, branch_id, created_at DESC, id);
CREATE UNIQUE INDEX uk_stock_movement_cycle_count ON stock_movements (tenant_id, branch_id, product_id, reference_id)
    WHERE reference_type = 'STOCK_CYCLE_COUNT';

ALTER TABLE stock_cycle_counts ENABLE ROW LEVEL SECURITY;
ALTER TABLE stock_cycle_counts FORCE ROW LEVEL SECURITY;
ALTER TABLE stock_cycle_count_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE stock_cycle_count_lines FORCE ROW LEVEL SECURITY;
DO $$
DECLARE tbl text;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        FOREACH tbl IN ARRAY ARRAY['stock_cycle_counts', 'stock_cycle_count_lines'] LOOP
            EXECUTE format('CREATE POLICY %I ON %I AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())', tbl||'_restrict', tbl);
            EXECUTE format('CREATE POLICY %I ON %I AS PERMISSIVE FOR SELECT TO businessos_app USING (true)', tbl||'_select', tbl);
            EXECUTE format('CREATE POLICY %I ON %I AS PERMISSIVE FOR INSERT TO businessos_app WITH CHECK (true)', tbl||'_insert', tbl);
            EXECUTE format('CREATE POLICY %I ON %I AS PERMISSIVE FOR UPDATE TO businessos_app USING (true) WITH CHECK (true)', tbl||'_update', tbl);
            EXECUTE format('GRANT SELECT, INSERT ON %I TO businessos_app', tbl);
        END LOOP;
        EXECUTE 'GRANT UPDATE (status, submitted_by, submitted_at, reviewed_by, reviewed_at, review_note) ON stock_cycle_counts TO businessos_app';
        EXECUTE 'GRANT UPDATE (actual_quantity, reason, movement_id) ON stock_cycle_count_lines TO businessos_app';
    END IF;
END $$;
