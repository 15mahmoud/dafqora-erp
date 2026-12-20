-- ============================================================
-- V5: Enable Row-Level Security and grant runtime privileges
-- BusinessOS Technical Blueprint v1.3.1-FINAL-BASELINE
--
-- This migration must run as businessos_migration (BYPASSRLS,
-- owns all tables).  It:
--   1. Enables and forces RLS on every tenant-scoped table.
--   2. Installs RESTRICTIVE + PERMISSIVE policies per table.
--   3. Grants DML to businessos_app (runtime role) if the role
--      already exists.  In production, pre-provision roles via
--      infra/db-provision.sql before running Flyway.
--
-- IDEMPOTENT GRANT: The GRANT statements and role-specific RLS
-- policies are wrapped in DO blocks that check pg_roles so that
-- the migration succeeds even in a fresh Testcontainers database
-- where businessos_app has not been pre-provisioned.
-- ============================================================

-- ============================================================
-- 1. ENABLE / FORCE RLS
-- ============================================================

ALTER TABLE tenants                  ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenants                  FORCE  ROW LEVEL SECURITY;

ALTER TABLE branches                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE branches                 FORCE  ROW LEVEL SECURITY;

ALTER TABLE tenant_memberships       ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_memberships       FORCE  ROW LEVEL SECURITY;

ALTER TABLE membership_branch_access ENABLE ROW LEVEL SECURITY;
ALTER TABLE membership_branch_access FORCE  ROW LEVEL SECURITY;

-- ============================================================
-- 2. HELPER FUNCTION: current_tenant_id()
--    Returns NULL when context is missing (safe fail-closed default).
-- ============================================================

CREATE OR REPLACE FUNCTION current_tenant_id()
RETURNS UUID
LANGUAGE sql
STABLE
AS $$
    SELECT NULLIF(current_setting('app.current_tenant_id', TRUE), '')::UUID;
$$;

-- ============================================================
-- 3–6. RLS POLICIES and GRANTs – conditionally applied only
--      when businessos_app role exists.
-- ============================================================

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN

        -- --------------------------------------------------------
        -- tenants: RESTRICTIVE + limited PERMISSIVE policies
        -- --------------------------------------------------------

        -- RESTRICTIVE: session must have this tenant's id as context
        EXECUTE 'CREATE POLICY tenants_restrict
            ON tenants
            AS RESTRICTIVE
            FOR ALL
            TO businessos_app
            USING (id = current_tenant_id())';

        -- PERMISSIVE SELECT: allow surviving-restrictive rows
        EXECUTE 'CREATE POLICY tenants_select
            ON tenants
            AS PERMISSIVE
            FOR SELECT
            TO businessos_app
            USING (TRUE)';

        -- PERMISSIVE UPDATE: own tenant record only
        EXECUTE 'CREATE POLICY tenants_update
            ON tenants
            AS PERMISSIVE
            FOR UPDATE
            TO businessos_app
            USING (id = current_tenant_id())';

        -- No PERMISSIVE INSERT → INSERT denied for businessos_app
        -- No PERMISSIVE DELETE → DELETE denied for businessos_app

        -- --------------------------------------------------------
        -- branches
        -- --------------------------------------------------------

        EXECUTE 'CREATE POLICY branches_restrict
            ON branches
            AS RESTRICTIVE
            FOR ALL
            TO businessos_app
            USING (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY branches_select
            ON branches
            AS PERMISSIVE
            FOR SELECT
            TO businessos_app
            USING (TRUE)';

        EXECUTE 'CREATE POLICY branches_insert
            ON branches
            AS PERMISSIVE
            FOR INSERT
            TO businessos_app
            WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY branches_update
            ON branches
            AS PERMISSIVE
            FOR UPDATE
            TO businessos_app
            USING (tenant_id = current_tenant_id())
            WITH CHECK (tenant_id = current_tenant_id())';

        -- No PERMISSIVE DELETE → DELETE denied for businessos_app

        -- --------------------------------------------------------
        -- tenant_memberships
        -- --------------------------------------------------------

        EXECUTE 'CREATE POLICY memberships_restrict
            ON tenant_memberships
            AS RESTRICTIVE
            FOR ALL
            TO businessos_app
            USING (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY memberships_select
            ON tenant_memberships
            AS PERMISSIVE
            FOR SELECT
            TO businessos_app
            USING (TRUE)';

        EXECUTE 'CREATE POLICY memberships_insert
            ON tenant_memberships
            AS PERMISSIVE
            FOR INSERT
            TO businessos_app
            WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY memberships_update
            ON tenant_memberships
            AS PERMISSIVE
            FOR UPDATE
            TO businessos_app
            USING (tenant_id = current_tenant_id())
            WITH CHECK (tenant_id = current_tenant_id())';

        -- No PERMISSIVE DELETE → DELETE denied for businessos_app

        -- --------------------------------------------------------
        -- membership_branch_access
        -- --------------------------------------------------------

        EXECUTE 'CREATE POLICY mba_restrict
            ON membership_branch_access
            AS RESTRICTIVE
            FOR ALL
            TO businessos_app
            USING (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY mba_select
            ON membership_branch_access
            AS PERMISSIVE
            FOR SELECT
            TO businessos_app
            USING (TRUE)';

        EXECUTE 'CREATE POLICY mba_insert
            ON membership_branch_access
            AS PERMISSIVE
            FOR INSERT
            TO businessos_app
            WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY mba_update
            ON membership_branch_access
            AS PERMISSIVE
            FOR UPDATE
            TO businessos_app
            USING (tenant_id = current_tenant_id())
            WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY mba_delete
            ON membership_branch_access
            AS PERMISSIVE
            FOR DELETE
            TO businessos_app
            USING (tenant_id = current_tenant_id())';

        -- --------------------------------------------------------
        -- DML grants to businessos_app
        -- --------------------------------------------------------

        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE
            ON users, tenants, branches, tenant_memberships, membership_branch_access
            TO businessos_app';

        EXECUTE 'GRANT USAGE, SELECT
            ON ALL SEQUENCES IN SCHEMA public
            TO businessos_app';

        EXECUTE 'ALTER DEFAULT PRIVILEGES FOR ROLE businessos_migration IN SCHEMA public
            GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO businessos_app';

        EXECUTE 'ALTER DEFAULT PRIVILEGES FOR ROLE businessos_migration IN SCHEMA public
            GRANT USAGE, SELECT ON SEQUENCES TO businessos_app';

        RAISE NOTICE 'V5: RLS policies and grants applied for businessos_app.';
    ELSE
        RAISE NOTICE 'V5: Role businessos_app not found – skipping role-specific policies and grants. Run infra/db-provision.sql to provision roles, then re-apply policies manually if needed.';
    END IF;
END;
$$;
