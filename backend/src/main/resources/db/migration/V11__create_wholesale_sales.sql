CREATE TABLE wholesale_customers (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    name_ar VARCHAR(255) NOT NULL,
    name_en VARCHAR(255),
    phone VARCHAR(30),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, id)
);

CREATE INDEX wholesale_customers_tenant_name ON wholesale_customers (tenant_id, name_ar, id);

CREATE TABLE wholesale_sales (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL,
    customer_id UUID NOT NULL,
    document_number VARCHAR(48) NOT NULL,
    total_amount NUMERIC(19,4) NOT NULL CHECK (total_amount >= 0),
    paid_amount NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (paid_amount >= 0),
    returned_amount NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (returned_amount >= 0),
    notes VARCHAR(1000),
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (paid_amount + returned_amount <= total_amount),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, document_number),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id,id),
    FOREIGN KEY (tenant_id, customer_id) REFERENCES wholesale_customers (tenant_id,id)
);

CREATE INDEX wholesale_sales_branch_date ON wholesale_sales (tenant_id, branch_id, created_at DESC, id);
CREATE INDEX wholesale_sales_customer_date ON wholesale_sales (tenant_id, customer_id, created_at DESC);

CREATE TABLE wholesale_sale_lines (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    sale_id UUID NOT NULL,
    product_id UUID NOT NULL,
    product_name VARCHAR(255) NOT NULL,
    position INT NOT NULL,
    quantity NUMERIC(19,4) NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(19,4) NOT NULL CHECK (unit_price >= 0),
    unit_cost NUMERIC(19,4) NOT NULL CHECK (unit_cost >= 0),
    tax_rate NUMERIC(5,2) NOT NULL CHECK (tax_rate >= 0),
    tax_inclusive BOOLEAN NOT NULL,
    line_total NUMERIC(19,4) NOT NULL CHECK (line_total >= 0),
    returned_quantity NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (returned_quantity >= 0 AND returned_quantity <= quantity),
    UNIQUE (tenant_id, sale_id, id),
    UNIQUE (tenant_id, sale_id, position),
    UNIQUE (tenant_id, sale_id, product_id),
    FOREIGN KEY (tenant_id, sale_id) REFERENCES wholesale_sales (tenant_id,id),
    FOREIGN KEY (tenant_id, product_id) REFERENCES products (tenant_id,id)
);

CREATE TABLE wholesale_sale_returns (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    sale_id UUID NOT NULL,
    amount NUMERIC(19,4) NOT NULL CHECK (amount >= 0),
    reason VARCHAR(255) NOT NULL,
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id, sale_id, id),
    FOREIGN KEY (tenant_id, sale_id) REFERENCES wholesale_sales (tenant_id,id)
);

CREATE TABLE wholesale_sale_return_lines (
    return_id UUID NOT NULL,
    line_id UUID NOT NULL,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    sale_id UUID NOT NULL,
    quantity NUMERIC(19,4) NOT NULL CHECK (quantity > 0),
    amount NUMERIC(19,4) NOT NULL CHECK (amount >= 0),
    PRIMARY KEY (return_id, line_id),
    FOREIGN KEY (tenant_id, sale_id, return_id) REFERENCES wholesale_sale_returns (tenant_id,sale_id,id),
    FOREIGN KEY (tenant_id, sale_id, line_id) REFERENCES wholesale_sale_lines (tenant_id,sale_id,id)
);

DO $$
DECLARE
    tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY['wholesale_customers','wholesale_sales','wholesale_sale_lines','wholesale_sale_returns','wholesale_sale_return_lines'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tbl);
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
            EXECUTE format('CREATE POLICY %I ON %I AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())', tbl || '_restrict', tbl);
            EXECUTE format('CREATE POLICY %I ON %I FOR SELECT TO businessos_app USING (TRUE)', tbl || '_select', tbl);
            EXECUTE format('CREATE POLICY %I ON %I FOR INSERT TO businessos_app WITH CHECK (TRUE)', tbl || '_insert', tbl);
            EXECUTE format('GRANT SELECT, INSERT ON %I TO businessos_app', tbl);
        END IF;
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        CREATE POLICY wholesale_sales_update ON wholesale_sales FOR UPDATE TO businessos_app USING (TRUE) WITH CHECK (TRUE);
        CREATE POLICY wholesale_sale_lines_update ON wholesale_sale_lines FOR UPDATE TO businessos_app USING (TRUE) WITH CHECK (TRUE);
        GRANT UPDATE (paid_amount, returned_amount) ON wholesale_sales TO businessos_app;
        GRANT UPDATE (returned_quantity) ON wholesale_sale_lines TO businessos_app;
    END IF;
END $$;
