ALTER TABLE wholesale_sales ADD COLUMN ordered_amount NUMERIC(19,4);
UPDATE wholesale_sales SET ordered_amount = total_amount;
ALTER TABLE wholesale_sales ALTER COLUMN ordered_amount SET NOT NULL,
  ADD CONSTRAINT wholesale_ordered_amount_check CHECK (ordered_amount >= total_amount);

ALTER TABLE wholesale_sale_lines ADD COLUMN sale_unit VARCHAR(8) NOT NULL DEFAULT 'PIECE',
  ADD COLUMN ordered_units NUMERIC(19,4), ADD COLUMN units_per_carton INT,
  ADD COLUMN delivered_quantity NUMERIC(19,4);
UPDATE wholesale_sale_lines SET ordered_units = quantity, delivered_quantity = quantity;
ALTER TABLE wholesale_sale_lines ALTER COLUMN ordered_units SET NOT NULL,
  ALTER COLUMN delivered_quantity SET NOT NULL,
  ADD CONSTRAINT wholesale_delivered_check CHECK (returned_quantity <= delivered_quantity AND delivered_quantity <= quantity),
  ADD CONSTRAINT wholesale_ordered_units_check CHECK (ordered_units > 0 AND (
    (sale_unit = 'PIECE' AND units_per_carton IS NULL AND ordered_units = quantity) OR
    (sale_unit = 'CARTON' AND units_per_carton IS NOT NULL AND units_per_carton BETWEEN 2 AND 1000000
     AND trunc(ordered_units) = ordered_units AND ordered_units * units_per_carton = quantity)));

CREATE TABLE wholesale_packaging (
  tenant_id UUID NOT NULL,
  product_id UUID NOT NULL,
  units_per_carton INT NOT NULL CHECK (units_per_carton BETWEEN 2 AND 1000000),
  PRIMARY KEY (tenant_id,product_id),
  FOREIGN KEY (tenant_id,product_id) REFERENCES products (tenant_id,id)
);

CREATE TABLE wholesale_customer_prices (
  tenant_id UUID NOT NULL,
  customer_id UUID NOT NULL,
  product_id UUID NOT NULL,
  unit_price NUMERIC(19,4) NOT NULL CHECK (unit_price >= 0),
  PRIMARY KEY (tenant_id,customer_id,product_id),
  FOREIGN KEY (tenant_id,customer_id) REFERENCES wholesale_customers (tenant_id,id),
  FOREIGN KEY (tenant_id,product_id) REFERENCES products (tenant_id,id)
);

CREATE TABLE wholesale_deliveries (
  id UUID PRIMARY KEY,
  tenant_id UUID NOT NULL,
  sale_id UUID NOT NULL,
  confirmed_by UUID NOT NULL REFERENCES users (id),
  confirmed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  UNIQUE (tenant_id,sale_id,id),
  FOREIGN KEY (tenant_id,sale_id) REFERENCES wholesale_sales (tenant_id,id)
);

CREATE TABLE wholesale_delivery_lines (
  tenant_id UUID NOT NULL,
  sale_id UUID NOT NULL,
  delivery_id UUID NOT NULL,
  line_id UUID NOT NULL,
  delivered_before NUMERIC(19,4) NOT NULL CHECK (delivered_before >= 0),
  quantity NUMERIC(19,4) NOT NULL CHECK (quantity > 0),
  unit_cost NUMERIC(19,4) NOT NULL CHECK (unit_cost >= 0),
  amount NUMERIC(19,4) NOT NULL CHECK (amount >= 0),
  PRIMARY KEY (delivery_id,line_id),
  UNIQUE (tenant_id,sale_id,line_id,delivered_before),
  FOREIGN KEY (tenant_id,sale_id,delivery_id) REFERENCES wholesale_deliveries (tenant_id,sale_id,id),
  FOREIGN KEY (tenant_id,sale_id,line_id) REFERENCES wholesale_sale_lines (tenant_id,sale_id,id)
);

DO $$
DECLARE tbl TEXT;
BEGIN
  FOREACH tbl IN ARRAY ARRAY['wholesale_packaging','wholesale_customer_prices','wholesale_deliveries','wholesale_delivery_lines'] LOOP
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
    CREATE POLICY wholesale_packaging_update ON wholesale_packaging FOR UPDATE TO businessos_app USING (TRUE) WITH CHECK (TRUE);
    CREATE POLICY wholesale_customer_prices_update ON wholesale_customer_prices FOR UPDATE TO businessos_app USING (TRUE) WITH CHECK (TRUE);
    GRANT UPDATE (units_per_carton) ON wholesale_packaging TO businessos_app;
    GRANT UPDATE (unit_price) ON wholesale_customer_prices TO businessos_app;
    GRANT UPDATE (total_amount) ON wholesale_sales TO businessos_app;
    GRANT UPDATE (delivered_quantity) ON wholesale_sale_lines TO businessos_app;
  END IF;
END $$;
