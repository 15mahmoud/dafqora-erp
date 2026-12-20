-- ============================================================
-- V2: Create tenants table
-- BusinessOS Technical Blueprint v1.3.1-FINAL-BASELINE
-- ============================================================

CREATE TABLE tenants (
    id                          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    business_name_ar            VARCHAR(255)  NOT NULL,
    business_name_en            VARCHAR(255)  NULL,
    commercial_registration_no  VARCHAR(50)   NULL,
    tax_registration_no         VARCHAR(15)   NULL,
    currency                    VARCHAR(3)    NOT NULL DEFAULT 'EGP',
    status                      VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE'
                                    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'TRIAL', 'ARCHIVED')),
    created_at                  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at                  TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_tenants_status ON tenants (status);
