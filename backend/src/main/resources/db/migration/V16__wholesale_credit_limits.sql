CREATE TABLE wholesale_credit_limits (
  tenant_id UUID NOT NULL,
  branch_id UUID NOT NULL,
  customer_id UUID NOT NULL,
  credit_limit NUMERIC(19,4) CHECK (credit_limit >= 0),
  updated_by UUID NOT NULL REFERENCES users(id),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (tenant_id,branch_id,customer_id),
  FOREIGN KEY (tenant_id,branch_id) REFERENCES branches(tenant_id,id),
  FOREIGN KEY (tenant_id,customer_id) REFERENCES wholesale_customers(tenant_id,id)
);

CREATE TABLE wholesale_credit_overrides (
  tenant_id UUID NOT NULL,
  branch_id UUID NOT NULL,
  customer_id UUID NOT NULL,
  sale_id UUID NOT NULL,
  credit_limit NUMERIC(19,4) NOT NULL CHECK (credit_limit >= 0),
  exposure_before NUMERIC NOT NULL CHECK (exposure_before >= 0),
  exposure_after NUMERIC NOT NULL CHECK (exposure_after > credit_limit AND exposure_after >= exposure_before),
  reason VARCHAR(255) NOT NULL CHECK (length(btrim(reason)) >= 3),
  overridden_by UUID NOT NULL REFERENCES users(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  PRIMARY KEY (tenant_id,sale_id),
  FOREIGN KEY (tenant_id,sale_id) REFERENCES wholesale_sales(tenant_id,id),
  FOREIGN KEY (tenant_id,branch_id) REFERENCES branches(tenant_id,id),
  FOREIGN KEY (tenant_id,customer_id) REFERENCES wholesale_customers(tenant_id,id)
);

DO $$
DECLARE tbl TEXT;
BEGIN
  FOREACH tbl IN ARRAY ARRAY['wholesale_credit_limits','wholesale_credit_overrides'] LOOP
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
    CREATE POLICY wholesale_credit_limits_update ON wholesale_credit_limits FOR UPDATE TO businessos_app USING (TRUE) WITH CHECK (TRUE);
    GRANT UPDATE (credit_limit,updated_by,updated_at) ON wholesale_credit_limits TO businessos_app;
  END IF;
END $$;
