-- ============================================================
-- V3: Create branches table
-- BusinessOS Technical Blueprint v1.3.1-FINAL-BASELINE
-- ============================================================

CREATE TABLE branches (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID          NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    code            VARCHAR(30)   NOT NULL,
    name_ar         VARCHAR(255)  NOT NULL,
    name_en         VARCHAR(255)  NULL,
    phone           VARCHAR(30)   NULL,
    governorate     VARCHAR(100)  NULL,
    city            VARCHAR(100)  NULL,
    street_address  TEXT          NULL,
    is_main_branch  BOOLEAN       NOT NULL DEFAULT FALSE,
    is_active       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_branches_tenant_code UNIQUE (tenant_id, code),
    CONSTRAINT uk_branches_tenant_id   UNIQUE (tenant_id, id)
);

-- Only one main branch allowed per tenant (partial unique index)
CREATE UNIQUE INDEX uk_branches_tenant_single_main
    ON branches (tenant_id)
    WHERE (is_main_branch = TRUE);

CREATE INDEX idx_branches_tenant        ON branches (tenant_id);
CREATE INDEX idx_branches_lookup        ON branches (tenant_id, is_active);
