# BusinessOS – Infrastructure

This directory contains infrastructure provisioning scripts and documentation.

---

## `db-provision.sql` – Database Role Provisioning

Provisions the two PostgreSQL roles required by BusinessOS **before** Flyway
runs for the first time.  This script must be executed once per environment
by a database administrator using a superuser (or database-owner) connection.

### Roles

| Role | Privileges | Purpose |
|---|---|---|
| `businessos_migration` | `BYPASSRLS`, schema owner | Flyway DDL migrations |
| `businessos_app` | `NOSUPERUSER`, `NOBYPASSRLS`, DML only | Spring Boot runtime |

### Required Environment Variables

| Variable | Description |
|---|---|
| `ADMIN_DB_URL` | Full JDBC/psql URL for a superuser connection |
| `DB_MIGRATION_PASSWORD` | Password for `businessos_migration` |
| `DB_APP_PASSWORD` | Password for `businessos_app` |

### Execution (Linux / macOS)

```bash
psql "$ADMIN_DB_URL" \
  -v migration_password="$DB_MIGRATION_PASSWORD" \
  -v app_password="$DB_APP_PASSWORD" \
  -f infra/db-provision.sql
```

### Execution (Windows PowerShell)

```powershell
psql $env:ADMIN_DB_URL `
  -v migration_password=$env:DB_MIGRATION_PASSWORD `
  -v app_password=$env:DB_APP_PASSWORD `
  -f infra\db-provision.sql
```

### Local Development

For the local `businessos-postgres` Docker container, run this once after
the container is created:

```powershell
# Set passwords for the session (never commit these)
$env:DB_MIGRATION_PASSWORD = "your_migration_local_password"
$env:DB_APP_PASSWORD       = "your_app_local_password"

psql "postgresql://<ADMIN_USER>:<ADMIN_PASSWORD>@localhost:5432/businessos_dev" `
  -v migration_password=$env:DB_MIGRATION_PASSWORD `
  -v app_password=$env:DB_APP_PASSWORD `
  -f infra\db-provision.sql
```

Then export the same values before starting the application:

```powershell
$env:DB_APP_USERNAME       = "businessos_app"
$env:DB_APP_PASSWORD       = "your_app_local_password"
$env:DB_MIGRATION_USERNAME = "businessos_migration"
$env:DB_MIGRATION_PASSWORD = "your_migration_local_password"
```

> **Never commit passwords to source control.**  
> Use a local `.env` file (git-ignored) or your IDE's run configuration
> to inject these variables at startup.

---

## Security Notes

- `businessos_app` is **not** the owner of any table, so `FORCE ROW LEVEL SECURITY`
  applies to all its queries without exception.
- DML grants to `businessos_app` are managed inside the V5 Flyway migration via
  `GRANT` and `ALTER DEFAULT PRIVILEGES`.
- Flyway credentials are **never** placed in the HikariCP runtime pool.
