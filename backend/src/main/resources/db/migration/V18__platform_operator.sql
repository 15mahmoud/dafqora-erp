-- Operator storage is deliberately outside the tenant runtime's privileges.

CREATE TABLE public.operator_company_access (
    tenant_id uuid PRIMARY KEY REFERENCES public.tenants(id) ON DELETE RESTRICT,
    enabled boolean NOT NULL,
    expires_on date,
    plan varchar(80),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE public.operator_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES public.tenants(id) ON DELETE RESTRICT,
    actor varchar(100) NOT NULL,
    before_state jsonb NOT NULL,
    after_state jsonb NOT NULL,
    reason varchar(240) NOT NULL,
    happened_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_operator_audit_company ON public.operator_audit (tenant_id, id DESC);

CREATE TABLE public.operator_auth_state (
    principal varchar(100) PRIMARY KEY,
    last_step bigint NOT NULL DEFAULT -1,
    bad_attempts integer NOT NULL DEFAULT 0,
    window_start timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE public.operator_used_recovery (
    digest varchar(64) PRIMARY KEY,
    consumed_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE public.operator_sessions (
    digest varchar(64) PRIMARY KEY,
    expires_at timestamptz NOT NULL
);

-- This view deliberately omits contact details and operational records.
CREATE VIEW public.operator_companies AS
  SELECT id, business_name_ar, business_name_en, status, created_at FROM public.tenants;

-- An expiry is inclusive in Cairo time. No effect on existing companies
-- until the operator records a policy; never reactivate an archived tenant.
CREATE FUNCTION public.operator_effective_status(p_tenant uuid, p_status varchar)
RETURNS varchar LANGUAGE sql STABLE SET search_path = pg_catalog AS $$
    SELECT CASE
      WHEN p_status IN ('ACTIVE', 'TRIAL') AND EXISTS (
        SELECT 1 FROM public.operator_company_access a WHERE a.tenant_id = p_tenant
          AND (NOT a.enabled OR a.expires_on < (now() AT TIME ZONE 'Africa/Cairo')::date)
      ) THEN 'SUSPENDED'::varchar
      ELSE p_status
    END
$$;
REVOKE ALL ON FUNCTION public.operator_effective_status(uuid, varchar) FROM PUBLIC;

CREATE OR REPLACE FUNCTION auth_list_user_memberships(p_user_id UUID)
RETURNS TABLE (
    membership_id      UUID,
    tenant_id          UUID,
    business_name_ar   VARCHAR,
    business_name_en   VARCHAR,
    currency           VARCHAR,
    tenant_status      VARCHAR,
    role               VARCHAR,
    default_branch_id  UUID,
    membership_active  BOOLEAN
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT
        m.id                 AS membership_id,
        t.id                 AS tenant_id,
        t.business_name_ar   AS business_name_ar,
        t.business_name_en   AS business_name_en,
        t.currency           AS currency,
        public.operator_effective_status(t.id, t.status) AS tenant_status,
        m.role               AS role,
        m.default_branch_id  AS default_branch_id,
        m.is_active          AS membership_active
    FROM tenant_memberships m
    JOIN tenants t ON t.id = m.tenant_id
    WHERE m.user_id = p_user_id
    ORDER BY t.created_at ASC;
$$;

CREATE OR REPLACE FUNCTION auth_get_session_membership(p_user_id UUID, p_tenant_id UUID)
RETURNS TABLE (
    user_active        BOOLEAN,
    membership_id      UUID,
    membership_active  BOOLEAN,
    role               VARCHAR,
    default_branch_id  UUID,
    tenant_status      VARCHAR,
    business_name_ar   VARCHAR,
    business_name_en   VARCHAR,
    currency           VARCHAR
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT
        u.is_active          AS user_active,
        m.id                 AS membership_id,
        m.is_active          AS membership_active,
        m.role               AS role,
        m.default_branch_id  AS default_branch_id,
        public.operator_effective_status(t.id, t.status) AS tenant_status,
        t.business_name_ar   AS business_name_ar,
        t.business_name_en   AS business_name_en,
        t.currency           AS currency
    FROM users u
    JOIN tenant_memberships m ON m.user_id = u.id AND m.tenant_id = p_tenant_id
    JOIN tenants t ON t.id = m.tenant_id
    WHERE u.id = p_user_id;
$$;


-- The baseline grants runtime default privileges on objects created by the migration
-- role in public. Explicitly undo them for every operator-owned object.
REVOKE ALL PRIVILEGES ON public.operator_company_access, public.operator_audit,
    public.operator_auth_state, public.operator_used_recovery, public.operator_sessions,
    public.operator_companies FROM PUBLIC;
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        REVOKE ALL PRIVILEGES ON public.operator_company_access, public.operator_audit,
            public.operator_auth_state, public.operator_used_recovery, public.operator_sessions,
            public.operator_companies FROM businessos_app;
        REVOKE ALL PRIVILEGES ON SEQUENCE public.operator_audit_id_seq FROM businessos_app;
    END IF;
END;
$$;
REVOKE ALL PRIVILEGES ON SEQUENCE public.operator_audit_id_seq FROM PUBLIC;
