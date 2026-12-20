-- ============================================================
-- V9: Purchasing, Suppliers, Cash Drawers & Payments Ledger
-- BusinessOS Stage 6
-- ============================================================

-- 1. Branch Cash Accounts / Drawers
CREATE TABLE cash_accounts (
    id               UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id        UUID            NOT NULL,
    name_ar          VARCHAR(150)    NOT NULL,
    account_type     VARCHAR(20)     NOT NULL DEFAULT 'CASH_DRAWER'
                         CHECK (account_type IN ('CASH_DRAWER', 'SAFE', 'BANK')),
    opening_balance  NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (opening_balance >= 0),
    current_balance  NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (current_balance >= 0),
    is_default       BOOLEAN         NOT NULL DEFAULT FALSE,
    is_active        BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_cash_accounts_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_cash_accounts_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uk_cash_accounts_branch_default
    ON cash_accounts (tenant_id, branch_id)
    WHERE (is_default = TRUE);

CREATE INDEX idx_cash_accounts_tenant_branch ON cash_accounts (tenant_id, branch_id);

-- 2. Append-only Cash Movements Ledger
CREATE TABLE cash_movements (
    id               UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id        UUID            NOT NULL,
    cash_account_id  UUID            NOT NULL,
    movement_type    VARCHAR(30)     NOT NULL
                         CHECK (movement_type IN (
                             'OPENING_BALANCE',
                             'INFLOW',
                             'OUTFLOW',
                             'TRANSFER_IN',
                             'TRANSFER_OUT',
                             'RECONCILIATION_SURPLUS',
                             'RECONCILIATION_SHORTAGE'
                         )),
    amount           NUMERIC(19, 4)  NOT NULL CHECK (amount > 0),
    signed_amount    NUMERIC(19, 4)  NOT NULL CHECK (signed_amount <> 0),
    balance_after    NUMERIC(19, 4)  NOT NULL CHECK (balance_after >= 0),
    reference_type   VARCHAR(40)     NULL,
    reference_id     UUID            NULL,
    notes            TEXT            NULL,
    created_by       UUID            NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at       TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_cash_movements_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_cash_movements_account
        FOREIGN KEY (tenant_id, cash_account_id)
        REFERENCES cash_accounts(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_cash_movements_account ON cash_movements (tenant_id, cash_account_id, created_at DESC);
CREATE INDEX idx_cash_movements_ref     ON cash_movements (tenant_id, reference_type, reference_id);

-- 3. Unified Payments (Single source of truth for actual money received/paid)
CREATE TABLE payments (
    id                  UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id           UUID            NOT NULL,
    cash_account_id     UUID            NULL,
    direction           VARCHAR(15)     NOT NULL CHECK (direction IN ('INBOUND', 'OUTBOUND')),
    party_type          VARCHAR(15)     NOT NULL CHECK (party_type IN ('CUSTOMER', 'SUPPLIER', 'WALK_IN')),
    party_id            UUID            NULL,
    payment_method      VARCHAR(20)     NOT NULL
                            CHECK (payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'INSTAPAY', 'WALLET')),
    amount              NUMERIC(19, 4)  NOT NULL CHECK (amount > 0),
    unallocated_amount  NUMERIC(19, 4)  NOT NULL CHECK (unallocated_amount >= 0 AND unallocated_amount <= amount),
    status              VARCHAR(15)     NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED', 'REVERSED')),
    reference_note      VARCHAR(255)    NULL,
    created_by          UUID            NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_payments_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_payments_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_payments_cash_account
        FOREIGN KEY (tenant_id, cash_account_id)
        REFERENCES cash_accounts(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_payments_party ON payments (tenant_id, party_type, party_id, created_at DESC);

-- 4. Payment Allocations (links a payment to a Sale or Purchase without creating new cash movements)
CREATE TABLE payment_allocations (
    id                UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    payment_id        UUID            NOT NULL,
    target_type       VARCHAR(15)     NOT NULL CHECK (target_type IN ('SALE', 'PURCHASE')),
    target_id         UUID            NOT NULL,
    allocated_amount  NUMERIC(19, 4)  NOT NULL CHECK (allocated_amount > 0),
    created_at        TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_alloc_payment
        FOREIGN KEY (tenant_id, payment_id)
        REFERENCES payments(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_payment_alloc_target ON payment_allocations (tenant_id, target_type, target_id);
CREATE INDEX idx_payment_alloc_pay    ON payment_allocations (tenant_id, payment_id);

-- 5. Suppliers
CREATE TABLE suppliers (
    id               UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    name_ar          VARCHAR(255)    NOT NULL,
    name_en          VARCHAR(255)    NULL,
    phone            VARCHAR(30)     NULL,
    email            VARCHAR(255)    NULL,
    tax_no           VARCHAR(30)     NULL,
    address          TEXT            NULL,
    current_balance  NUMERIC(19, 4)  NOT NULL DEFAULT 0, -- >0 means amount owed TO supplier; <0 means supplier advance credit
    is_active        BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_suppliers_tenant_id UNIQUE (tenant_id, id)
);

CREATE INDEX idx_suppliers_tenant_active ON suppliers (tenant_id, is_active, name_ar);

-- 6. Purchase Invoices
CREATE TABLE purchase_invoices (
    id                    UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id             UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    branch_id             UUID            NOT NULL,
    supplier_id           UUID            NOT NULL,
    invoice_number        VARCHAR(64)     NOT NULL,
    status                VARCHAR(20)     NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED', 'REVERSED')),
    subtotal              NUMERIC(19, 4)  NOT NULL CHECK (subtotal >= 0),
    discount_amount       NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (discount_amount >= 0),
    tax_total             NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (tax_total >= 0),
    total_amount          NUMERIC(19, 4)  NOT NULL CHECK (total_amount >= 0),
    paid_amount           NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (paid_amount >= 0),
    notes                 TEXT            NULL,
    reversal_reason       TEXT            NULL,
    reversed_at           TIMESTAMPTZ     NULL,
    reversed_by           UUID            NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_by            UUID            NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    created_at            TIMESTAMPTZ     NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_purchase_invoices_tenant_id     UNIQUE (tenant_id, id),
    CONSTRAINT uk_purchase_invoices_tenant_number UNIQUE (tenant_id, invoice_number),
    CONSTRAINT fk_purchase_branch
        FOREIGN KEY (tenant_id, branch_id)
        REFERENCES branches(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_purchase_supplier
        FOREIGN KEY (tenant_id, supplier_id)
        REFERENCES suppliers(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_purchase_invoices_branch ON purchase_invoices (tenant_id, branch_id, created_at DESC);
CREATE INDEX idx_purchase_invoices_supp   ON purchase_invoices (tenant_id, supplier_id, created_at DESC);

-- 7. Purchase Invoice Items
CREATE TABLE purchase_invoice_items (
    id                   UUID            PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id            UUID            NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    purchase_invoice_id  UUID            NOT NULL,
    product_id           UUID            NOT NULL,
    quantity             NUMERIC(19, 4)  NOT NULL CHECK (quantity > 0),
    unit_cost            NUMERIC(19, 4)  NOT NULL CHECK (unit_cost >= 0),
    tax_rate             NUMERIC(5, 2)   NOT NULL DEFAULT 0 CHECK (tax_rate >= 0),
    line_tax             NUMERIC(19, 4)  NOT NULL DEFAULT 0 CHECK (line_tax >= 0),
    line_total           NUMERIC(19, 4)  NOT NULL CHECK (line_total >= 0),
    CONSTRAINT fk_pi_item_invoice
        FOREIGN KEY (tenant_id, purchase_invoice_id)
        REFERENCES purchase_invoices(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pi_item_product
        FOREIGN KEY (tenant_id, product_id)
        REFERENCES products(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_pi_items_invoice ON purchase_invoice_items (tenant_id, purchase_invoice_id);

-- ---------------------------------------------------------------------------
-- Row-Level Security on all new tables
-- ---------------------------------------------------------------------------

ALTER TABLE cash_accounts          ENABLE ROW LEVEL SECURITY;
ALTER TABLE cash_accounts          FORCE  ROW LEVEL SECURITY;
ALTER TABLE cash_movements         ENABLE ROW LEVEL SECURITY;
ALTER TABLE cash_movements         FORCE  ROW LEVEL SECURITY;
ALTER TABLE payments               ENABLE ROW LEVEL SECURITY;
ALTER TABLE payments               FORCE  ROW LEVEL SECURITY;
ALTER TABLE payment_allocations    ENABLE ROW LEVEL SECURITY;
ALTER TABLE payment_allocations    FORCE  ROW LEVEL SECURITY;
ALTER TABLE suppliers              ENABLE ROW LEVEL SECURITY;
ALTER TABLE suppliers              FORCE  ROW LEVEL SECURITY;
ALTER TABLE purchase_invoices      ENABLE ROW LEVEL SECURITY;
ALTER TABLE purchase_invoices      FORCE  ROW LEVEL SECURITY;
ALTER TABLE purchase_invoice_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE purchase_invoice_items FORCE  ROW LEVEL SECURITY;

DO $$
DECLARE
    tbl TEXT;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        FOREACH tbl IN ARRAY ARRAY[
            'cash_accounts', 'cash_movements', 'payments', 'payment_allocations',
            'suppliers', 'purchase_invoices', 'purchase_invoice_items'
        ] LOOP
            EXECUTE format('CREATE POLICY %I ON %I AS RESTRICTIVE FOR ALL TO businessos_app USING (tenant_id = current_tenant_id())', tbl || '_restrict', tbl);
            EXECUTE format('CREATE POLICY %I ON %I AS PERMISSIVE FOR SELECT TO businessos_app USING (TRUE)', tbl || '_select', tbl);
            EXECUTE format('CREATE POLICY %I ON %I AS PERMISSIVE FOR INSERT TO businessos_app WITH CHECK (tenant_id = current_tenant_id())', tbl || '_insert', tbl);
            IF tbl NOT IN ('cash_movements', 'payment_allocations', 'purchase_invoice_items') THEN
                EXECUTE format('CREATE POLICY %I ON %I AS PERMISSIVE FOR UPDATE TO businessos_app USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id())', tbl || '_update', tbl);
            END IF;
        END LOOP;

        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE ON cash_accounts, cash_movements, payments, payment_allocations, suppliers, purchase_invoices, purchase_invoice_items TO businessos_app';
    END IF;
END;
$$;
