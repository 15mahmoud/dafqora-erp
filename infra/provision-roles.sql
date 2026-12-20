-- Run once against an empty, dedicated database as the environment's database owner/admin.
-- Set psql variables migration_password and app_password using securely injected values.
CREATE ROLE businessos_migration LOGIN NOSUPERUSER BYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD :'migration_password';
CREATE ROLE businessos_app LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE PASSWORD :'app_password';
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO businessos_migration;
GRANT USAGE ON SCHEMA public TO businessos_app;
