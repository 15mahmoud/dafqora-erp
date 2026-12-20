-- Retain the V14 target-type constraint; the legacy width cannot store OPENING_RECEIVABLE.
ALTER TABLE payment_allocations ALTER COLUMN target_type TYPE VARCHAR(20);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        CREATE POLICY opening_receivables_update ON opening_receivables FOR UPDATE TO businessos_app
            USING (tenant_id = current_tenant_id()) WITH CHECK (tenant_id = current_tenant_id());
        GRANT UPDATE (paid_amount) ON opening_receivables TO businessos_app;
    END IF;
END $$;
