-- Orders reserve no stock and create no payable. Each receipt references an order
-- and produces exactly one append-only stock movement per received line.
CREATE TABLE purchase_orders (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    supplier_id UUID NOT NULL,
    order_number VARCHAR(64) NOT NULL CHECK (btrim(order_number) <> ''),
    status VARCHAR(12) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','PARTIAL','RECEIVED')),
    ordered_total NUMERIC(19,4) NOT NULL CHECK (ordered_total >= 0),
    notes VARCHAR(2000),
    created_by UUID NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, branch_id, supplier_id, id),
    UNIQUE (tenant_id, order_number),
    FOREIGN KEY (tenant_id, branch_id) REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, supplier_id) REFERENCES suppliers(tenant_id, id) ON DELETE RESTRICT
);

CREATE TABLE purchase_order_lines (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    order_id UUID NOT NULL,
    product_id UUID NOT NULL,
    quantity NUMERIC(19,4) NOT NULL CHECK (quantity > 0),
    received_quantity NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (received_quantity >= 0 AND received_quantity <= quantity),
    unit_cost NUMERIC(19,4) NOT NULL CHECK (unit_cost >= 0),
    tax_rate NUMERIC(5,2) NOT NULL CHECK (tax_rate >= 0 AND tax_rate <= 100),
    UNIQUE (tenant_id, order_id, product_id),
    FOREIGN KEY (tenant_id, order_id) REFERENCES purchase_orders(tenant_id, id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, product_id) REFERENCES products(tenant_id, id) ON DELETE RESTRICT
);

-- Nullable so preexisting purchase invoices remain unaffected by this migration.
ALTER TABLE purchase_invoices ADD COLUMN purchase_order_id UUID;
ALTER TABLE purchase_invoices ADD CONSTRAINT fk_purchase_invoice_order
    FOREIGN KEY (tenant_id, branch_id, supplier_id, purchase_order_id)
    REFERENCES purchase_orders(tenant_id, branch_id, supplier_id, id) ON DELETE RESTRICT;

CREATE INDEX idx_purchase_orders_branch ON purchase_orders (tenant_id, branch_id, created_at DESC);
CREATE INDEX idx_purchase_invoice_order ON purchase_invoices (tenant_id, purchase_order_id);

ALTER TABLE purchase_orders ENABLE ROW LEVEL SECURITY;
ALTER TABLE purchase_orders FORCE ROW LEVEL SECURITY;
ALTER TABLE purchase_order_lines ENABLE ROW LEVEL SECURITY;
ALTER TABLE purchase_order_lines FORCE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        CREATE POLICY purchase_orders_tenant ON purchase_orders
            TO businessos_app USING (tenant_id = current_tenant_id())
            WITH CHECK (tenant_id = current_tenant_id());
        CREATE POLICY purchase_order_lines_tenant ON purchase_order_lines
            TO businessos_app USING (tenant_id = current_tenant_id())
            WITH CHECK (tenant_id = current_tenant_id());
        GRANT SELECT, INSERT ON purchase_orders, purchase_order_lines TO businessos_app;
        GRANT UPDATE (status) ON purchase_orders TO businessos_app;
        GRANT UPDATE (received_quantity) ON purchase_order_lines TO businessos_app;
        REVOKE DELETE ON suppliers, purchase_invoices, purchase_invoice_items FROM businessos_app;
    END IF;
END;
$$;
