CREATE TABLE opening_balance_batches (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL,
    inventory_count INTEGER NOT NULL CHECK (inventory_count BETWEEN 0 AND 5000),
    receivables_count INTEGER NOT NULL CHECK (receivables_count BETWEEN 0 AND 2000),
    payables_count INTEGER NOT NULL CHECK (payables_count BETWEEN 0 AND 2000),
    inventory_value NUMERIC(19,4) NOT NULL CHECK (inventory_value >= 0),
    receivables_total NUMERIC(19,4) NOT NULL CHECK (receivables_total >= 0),
    payables_total NUMERIC(19,4) NOT NULL CHECK (payables_total >= 0),
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (inventory_count + receivables_count + payables_count > 0),
    UNIQUE (tenant_id, branch_id),
    UNIQUE (tenant_id, branch_id, id),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id,id)
);

CREATE TABLE opening_receivables (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    customer_id UUID NOT NULL,
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    paid_amount NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (paid_amount >= 0 AND paid_amount <= amount),
    due_date DATE,
    reference VARCHAR(80) NOT NULL CHECK (btrim(reference) <> ''),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id,id),
    UNIQUE (tenant_id,branch_id,customer_id,reference),
    FOREIGN KEY (tenant_id,branch_id,batch_id) REFERENCES opening_balance_batches(tenant_id,branch_id,id),
    FOREIGN KEY (tenant_id,customer_id) REFERENCES wholesale_customers(tenant_id,id)
);
CREATE INDEX opening_receivables_party ON opening_receivables(tenant_id,customer_id,branch_id);

CREATE TABLE opening_payables (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL,
    batch_id UUID NOT NULL,
    supplier_id UUID NOT NULL,
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    paid_amount NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (paid_amount >= 0 AND paid_amount <= amount),
    due_date DATE,
    reference VARCHAR(80) NOT NULL CHECK (btrim(reference) <> ''),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (tenant_id,id),
    UNIQUE (tenant_id,branch_id,supplier_id,reference),
    FOREIGN KEY (tenant_id,branch_id,batch_id) REFERENCES opening_balance_batches(tenant_id,branch_id,id),
    FOREIGN KEY (tenant_id,supplier_id) REFERENCES suppliers(tenant_id,id)
);
CREATE INDEX opening_payables_party ON opening_payables(tenant_id,supplier_id,branch_id);

DO $$
DECLARE tbl TEXT;
BEGIN
    FOREACH tbl IN ARRAY ARRAY['opening_balance_batches','opening_receivables','opening_payables'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tbl);
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
            EXECUTE format('CREATE POLICY %I ON %I AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())', tbl || '_tenant', tbl);
            EXECUTE format('CREATE POLICY %I ON %I FOR SELECT TO businessos_app USING (TRUE)', tbl || '_select', tbl);
            EXECUTE format('CREATE POLICY %I ON %I FOR INSERT TO businessos_app WITH CHECK (TRUE)', tbl || '_insert', tbl);
            EXECUTE format('GRANT SELECT, INSERT ON %I TO businessos_app', tbl);
        END IF;
    END LOOP;
END $$;
