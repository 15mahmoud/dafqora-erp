-- ============================================================
-- V6: Refresh Tokens, Idempotency Keys, Onboarding Policy &
--     Security-Definer Auth Lookups
-- BusinessOS Stage 2
-- ============================================================

-- 1. Refresh Tokens (tenant-scoped, SHA-256 hashed, rotatable)
CREATE TABLE refresh_tokens (
    id              UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID          NOT NULL REFERENCES users(id)   ON DELETE CASCADE,
    tenant_id       UUID          NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    membership_id   UUID          NOT NULL,
    token_hash      VARCHAR(64)   NOT NULL,
    expires_at      TIMESTAMPTZ   NOT NULL,
    revoked_at      TIMESTAMPTZ   NULL,
    replaced_by_id  UUID          NULL REFERENCES refresh_tokens(id) ON DELETE SET NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_refresh_tokens_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_tokens_membership
        FOREIGN KEY (tenant_id, membership_id)
        REFERENCES tenant_memberships(tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_refresh_tokens_user_tenant ON refresh_tokens (user_id, tenant_id);
CREATE INDEX idx_refresh_tokens_expires     ON refresh_tokens (expires_at);

-- 2. Idempotency Keys (tenant-scoped deduplication for financial & stock ops)
CREATE TABLE idempotency_keys (
    id               UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID          NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    idempotency_key  VARCHAR(128)  NOT NULL,
    scope            VARCHAR(60)   NOT NULL,
    request_hash     VARCHAR(64)   NOT NULL,
    response_status  INTEGER       NOT NULL,
    response_body    TEXT          NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_idempotency_tenant_scope_key UNIQUE (tenant_id, scope, idempotency_key)
);

CREATE INDEX idx_idempotency_created ON idempotency_keys (created_at);

-- 3. Enable & Force RLS on new tenant-scoped tables
ALTER TABLE refresh_tokens   ENABLE ROW LEVEL SECURITY;
ALTER TABLE refresh_tokens   FORCE  ROW LEVEL SECURITY;

ALTER TABLE idempotency_keys ENABLE ROW LEVEL SECURITY;
ALTER TABLE idempotency_keys FORCE  ROW LEVEL SECURITY;

-- 4. Role-gated policies & grants for businessos_app
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN

        -- Allow controlled tenant onboarding when app.current_tenant_id matches new row id
        EXECUTE 'CREATE POLICY tenants_insert
            ON tenants
            AS PERMISSIVE
            FOR INSERT
            TO businessos_app
            WITH CHECK (id = current_tenant_id())';

        -- refresh_tokens RLS
        EXECUTE 'CREATE POLICY refresh_tokens_restrict
            ON refresh_tokens
            AS RESTRICTIVE
            FOR ALL
            TO businessos_app
            USING (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY refresh_tokens_select
            ON refresh_tokens
            AS PERMISSIVE
            FOR SELECT
            TO businessos_app
            USING (TRUE)';

        EXECUTE 'CREATE POLICY refresh_tokens_insert
            ON refresh_tokens
            AS PERMISSIVE
            FOR INSERT
            TO businessos_app
            WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY refresh_tokens_update
            ON refresh_tokens
            AS PERMISSIVE
            FOR UPDATE
            TO businessos_app
            USING (tenant_id = current_tenant_id())
            WITH CHECK (tenant_id = current_tenant_id())';

        -- idempotency_keys RLS
        EXECUTE 'CREATE POLICY idempotency_restrict
            ON idempotency_keys
            AS RESTRICTIVE
            FOR ALL
            TO businessos_app
            USING (tenant_id = current_tenant_id())';

        EXECUTE 'CREATE POLICY idempotency_select
            ON idempotency_keys
            AS PERMISSIVE
            FOR SELECT
            TO businessos_app
            USING (TRUE)';

        EXECUTE 'CREATE POLICY idempotency_insert
            ON idempotency_keys
            AS PERMISSIVE
            FOR INSERT
            TO businessos_app
            WITH CHECK (tenant_id = current_tenant_id())';

        EXECUTE 'GRANT SELECT, INSERT, UPDATE, DELETE
            ON refresh_tokens, idempotency_keys
            TO businessos_app';
    END IF;
END;
$$;

-- 5. Security-definer auth helper functions (run with owner's BYPASSRLS,
--    strictly scoped to authenticated user_id / exact token_hash lookups
--    when app.current_tenant_id is not yet established).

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
        t.status             AS tenant_status,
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
        t.status             AS tenant_status,
        t.business_name_ar   AS business_name_ar,
        t.business_name_en   AS business_name_en,
        t.currency           AS currency
    FROM users u
    JOIN tenant_memberships m ON m.user_id = u.id AND m.tenant_id = p_tenant_id
    JOIN tenants t ON t.id = m.tenant_id
    WHERE u.id = p_user_id;
$$;

CREATE OR REPLACE FUNCTION auth_find_refresh_token(p_token_hash VARCHAR)
RETURNS TABLE (
    id              UUID,
    user_id         UUID,
    tenant_id       UUID,
    membership_id   UUID,
    expires_at      TIMESTAMPTZ,
    revoked_at      TIMESTAMPTZ
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT
        rt.id,
        rt.user_id,
        rt.tenant_id,
        rt.membership_id,
        rt.expires_at,
        rt.revoked_at
    FROM refresh_tokens rt
    WHERE rt.token_hash = p_token_hash;
$$;

REVOKE ALL ON FUNCTION auth_list_user_memberships(UUID) FROM PUBLIC;
REVOKE ALL ON FUNCTION auth_get_session_membership(UUID, UUID) FROM PUBLIC;
REVOKE ALL ON FUNCTION auth_find_refresh_token(VARCHAR) FROM PUBLIC;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'businessos_app') THEN
        EXECUTE 'GRANT EXECUTE ON FUNCTION auth_list_user_memberships(UUID) TO businessos_app';
        EXECUTE 'GRANT EXECUTE ON FUNCTION auth_get_session_membership(UUID, UUID) TO businessos_app';
        EXECUTE 'GRANT EXECUTE ON FUNCTION auth_find_refresh_token(VARCHAR) TO businessos_app';
    END IF;
END;
$$;
