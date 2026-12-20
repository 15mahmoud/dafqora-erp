-- =============================================================================
-- V1__create_users_table.sql
-- Module: Identity (Global User Directory)
-- Engine: PostgreSQL 17
-- =============================================================================

CREATE TABLE users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email VARCHAR(255) NULL,
    phone VARCHAR(30) NULL,
    password_hash VARCHAR(255) NOT NULL,
    full_name VARCHAR(255) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_users_email_or_phone CHECK (email IS NOT NULL OR phone IS NOT NULL),
    CONSTRAINT uk_users_phone UNIQUE (phone)
);

-- Case-insensitive normalized email uniqueness
CREATE UNIQUE INDEX uk_users_lower_email ON users (LOWER(email)) WHERE email IS NOT NULL;
