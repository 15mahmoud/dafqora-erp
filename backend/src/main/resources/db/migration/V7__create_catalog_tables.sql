-- ============================================================
-- V7: Product Catalog (categories, products + RLS)
-- BusinessOS Stage 4
-- ============================================================

CREATE TABLE categories (
    id          UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   UUID          NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    name_ar     VARCHAR(150)  NOT NULL,
    name_en     VARCHAR(150)  NULL,
    is_active   BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_categories_tenant_id      UNIQUE (tenant_id, id),
    CONSTRAINT uk_categories_tenant_name_ar UNIQUE (tenant_id, name_ar)
);

CREATE INDEX idx_categories_tenant_active ON categories (tenant_id, is_active);

-- ---------------------------------------------------------------------------

CREATE TABLE products (
    id                   UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id            UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    category_id          UUID            NULL,
    sku                  VARCHAR(64)     NOT NULL,
    barcode              VARCHAR(64)     NULL,
    name_ar              VARCHAR(255)    NOT NULL,
    name_en              VARCHAR(255)    NULL,
    unit_of_measure      VARCHAR(20)     NOT NULL
                             CHECK (unit_of_measure IN (
                                 'PIECE', 'KG', 'GRAM', 'LITER', 'ML', 'PACK', 'CARTON', 'BOX', 'METER'
                             )),
    allow_decimal_qty    BOOLEAN         NOT NULL DEFAULT FALSE,
    default_cost_price   NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (default_cost_price >= 0),
    selling_price        NUMERIC(19, 4)  NOT NULL CHECK (selling_price >= 0),
    tax_rate             NUMERIC(5, 2)   NOT NULL DEFAULT 0.00 CHECK (tax_rate >= 0 AND tax_rate <= 100),
    tax_inclusive        BOOLEAN         NOT NULL DEFAULT FALSE,
    min_stock_threshold  NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (min_stock_threshold >= 0),
    is_active            BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at           TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_products_tenant_id  UNIQUE (tenant_id, id),
    CONSTRAINT uk_products_tenant_sku UNIQUE (tenant_id, sku),
    CONSTRAINT fk_products_category
        FOREIGN KEY (tenant_id, category_id)
        REFERENCES categories(tenant_id, id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uk_products_tenant_barcode
    ON products (tenant_id, barcode)
    WHERE barcode IS NOT NULL;

CREATE INDEX idx_products_tenant_active   ON products (tenant_id, is_active, name_ar);
CREATE INDEX idx_products_tenant_category ON products (tenant_id, category_id);

-- ---------------------------------------------------------------------------
-- Row-Level Security
-- ---------------------------------------------------------------------------

ALTER TABLE categories ENABLE ROW LEVEL SECURITY;
ALTER TABLE categories FORCE  ROW LEVEL SECURITY;

ALTER TABLE products   ENABLE ROW LEVEL SECURITY;
ALTER TABLE products   FORCE  ROW LEVEL SECURITY;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        EXECUTE 'CREATE POLICY categories_restrict ON categories AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY categories_select   ON categories AS PERMISSIVE FOR SELECT TO businessos_app USING (TRUE)';
        EXECUTE 'CREATE POLICY categories_insert   ON categories AS PERMISSIVE FOR INSERT TO businessos_app WITH CHECK (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY categories_update   ON categories AS PERMISSIVE FOR UPDATE TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY products_restrict   ON products AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY products_select     ON products AS PERMISSIVE FOR SELECT TO businessos_app USING (TRUE)';
        EXECUTE 'CREATE POLICY products_insert     ON products AS PERMISSIVE FOR INSERT TO businessos_app WITH CHECK (tenant_id = current_tenant_id())';
        EXECUTE 'CREATE POLICY products_update     ON products AS PERMISSIVE FOR UPDATE TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON categories, products TO businessos_app';
    END IF;
END;
$$;
