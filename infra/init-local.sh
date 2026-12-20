#!/bin/sh
set -eu
# Runs only when the disposable local database volume is initialized for the first time.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv migration_password DB_MIGRATION_PASSWORD
\getenv app_password DB_APP_PASSWORD
\i /opt/daq/provision-roles.sql
SQL
