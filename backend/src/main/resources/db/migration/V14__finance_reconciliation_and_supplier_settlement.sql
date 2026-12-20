-- Correcting payments remain posted and offset the original; never remove history.
ALTER TABLE payments ADD COLUMN reverses_payment_id UUID NULL;
ALTER TABLE payments ADD CONSTRAINT finance_payment_reverses_tenant
    FOREIGN KEY (tenant_id, reverses_payment_id) REFERENCES payments(tenant_id,id);
ALTER TABLE payments ADD CONSTRAINT finance_payment_reversal_shape
    CHECK (reverses_payment_id IS NULL OR (reverses_payment_id <> id AND party_type='SUPPLIER' AND direction='INBOUND'));
CREATE UNIQUE INDEX finance_payment_one_reversal
    ON payments(tenant_id,reverses_payment_id) WHERE reverses_payment_id IS NOT NULL;
CREATE INDEX finance_payments_branch_created ON payments(tenant_id,branch_id,created_at DESC,id);
CREATE INDEX finance_payments_supplier_branch ON payments(tenant_id,branch_id,party_id)
    WHERE party_type='SUPPLIER' AND status='POSTED';
CREATE INDEX finance_cash_branch_created ON cash_movements(tenant_id,branch_id,created_at);

CREATE TABLE finance_reconciliation_events (
    id UUID PRIMARY KEY,
    event_sequence BIGINT GENERATED ALWAYS AS IDENTITY,
    tenant_id UUID NOT NULL REFERENCES tenants(id),
    branch_id UUID NOT NULL,
    business_date DATE NOT NULL,
    event_type VARCHAR(10) NOT NULL CHECK (event_type IN ('COUNT','REVIEW')),
    count_event_id UUID NULL,
    expected_cash NUMERIC(23,4) NOT NULL,
    expected_noncash NUMERIC(23,4) NOT NULL,
    actual_cash NUMERIC(19,4) NOT NULL CHECK (actual_cash >= 0),
    actual_noncash NUMERIC(19,4) NOT NULL,
    source_count BIGINT NOT NULL CHECK (source_count >= 0),
    reason VARCHAR(500) NULL,
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (tenant_id,branch_id,business_date,id),
    FOREIGN KEY (tenant_id,branch_id) REFERENCES branches(tenant_id,id),
    FOREIGN KEY (tenant_id,branch_id,business_date,count_event_id)
        REFERENCES finance_reconciliation_events(tenant_id,branch_id,business_date,id),
    CHECK ((event_type='COUNT' AND count_event_id IS NULL) OR
           (event_type='REVIEW' AND count_event_id IS NOT NULL AND length(trim(reason))>0 AND reason IS NOT NULL))
);
CREATE INDEX finance_reconciliations_day
    ON finance_reconciliation_events(tenant_id,branch_id,business_date,event_sequence DESC);

ALTER TABLE finance_reconciliation_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE finance_reconciliation_events FORCE ROW LEVEL SECURITY;
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname='businessos_app') THEN
       CREATE POLICY finance_reconciliation_tenant ON finance_reconciliation_events AS RESTRICTIVE FOR ALL
            TO businessos_app USING (tenant_id=current_tenant_id()) WITH CHECK (tenant_id=current_tenant_id());
       CREATE POLICY finance_reconciliation_read ON finance_reconciliation_events FOR SELECT
            TO businessos_app USING (TRUE);
       CREATE POLICY finance_reconciliation_insert ON finance_reconciliation_events FOR INSERT
            TO businessos_app WITH CHECK (TRUE);
       GRANT SELECT, INSERT ON finance_reconciliation_events TO businessos_app;
    END IF;
END $$;

ALTER TABLE payment_allocations DROP CONSTRAINT payment_allocations_target_type_check;
ALTER TABLE payment_allocations ADD CONSTRAINT payment_allocations_target_type_check
    CHECK (target_type IN ('SALE','PURCHASE','OPENING_PAYABLE','OPENING_RECEIVABLE'));
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname='businessos_app') THEN
        CREATE POLICY opening_payables_payment_update ON opening_payables FOR UPDATE TO businessos_app
             USING (TRUE) WITH CHECK (TRUE);
        GRANT UPDATE (paid_amount) ON opening_payables TO businessos_app;
    END IF;
END $$;

-- The application corrects posted payments through new entries, never edits old ones.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname='businessos_app') THEN
        REVOKE UPDATE, DELETE ON payments, payment_allocations FROM businessos_app;
    END IF;
END $$;
