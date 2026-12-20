-- ============================================================
-- V4: Create tenant_memberships and membership_branch_access
-- BusinessOS Technical Blueprint v1.3.1-FINAL-BASELINE
-- ============================================================

CREATE TABLE tenant_memberships (
    id                 UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id          UUID          NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    user_id            UUID          NOT NULL REFERENCES users(id)   ON DELETE RESTRICT,
    role               VARCHAR(30)   NOT NULL
                           CHECK (role IN (
                               'ROLE_OWNER',
                               'ROLE_BRANCH_MANAGER',
                               'ROLE_CASHIER',
                               'ROLE_INVENTORY_CLERK'
                           )),
    pos_pin_hash       VARCHAR(255)  NULL,
    default_branch_id  UUID          NULL,
    is_active          BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_memberships_tenant_user UNIQUE (tenant_id, user_id),
    CONSTRAINT uk_memberships_tenant_id   UNIQUE (tenant_id, id),
    CONSTRAINT fk_memberships_default_branch
        FOREIGN KEY (tenant_id, default_branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_memberships_tenant ON tenant_memberships (tenant_id);
CREATE INDEX idx_memberships_user   ON tenant_memberships (user_id);

-- ---------------------------------------------------------------------------

CREATE TABLE membership_branch_access (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id      UUID         NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    membership_id  UUID         NOT NULL,
    branch_id      UUID         NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_membership_branch_access UNIQUE (tenant_id, membership_id, branch_id),
    CONSTRAINT fk_branch_access_membership
        FOREIGN KEY (tenant_id, membership_id)
        REFERENCES tenant_memberships(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_branch_access_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_mba_tenant_member ON membership_branch_access (tenant_id, membership_id);
