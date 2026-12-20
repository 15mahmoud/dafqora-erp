# Dafqora Distribution

Dafqora is a bilingual Arabic/English operations workspace for wholesalers and distributors. It brings warehouse stock, deliveries, customer collections, and supplier payments together.

## Features

- Inventory catalog, pack sizes, transfers, auditable movements, and cycle counts with approval.
- Immediate sales and staged deliveries; stock and receivables are recorded when goods are delivered. Branch-level credit limits and authorized overrides.
- Purchase orders, partial receipts, supplier payables and payouts, customer collections, printable statements, and cash reconciliation.
- CSV catalog import and a separate opening-balance workflow for inventory, receivables, and payables.
- Company and branch workspaces, role-based access, and branch-level JSON exports.

## Run locally

Install Docker with Linux containers and Docker Compose v2. On Windows PowerShell, run:

```powershell
./start-local.ps1
```

On other systems, copy `.env.example` to `.env`, set distinct passwords and a fresh Base64-encoded JWT secret of at least 32 random bytes, then run `docker compose up --build`.

Open [http://127.0.0.1:8096/](http://127.0.0.1:8096/) and create a test company. The supplied Compose configuration binds to loopback and is for local evaluation, not public hosting. Never commit your `.env`.

## Documentation and testing

- [Arabic user guide](frontend/public/guide/index.html)
- [Release notes and test evidence](docs/DISTRIBUTOR_RELEASE_1.1.md)
- [Cutover, backup, and rollback](docs/DISTRIBUTOR_CUTOVER.md)
- [Verification instructions](qa/README.md)

The stack uses Java 21, Spring Boot, Angular, PostgreSQL 17, and Flyway. Verification covers backend and frontend tests, API and browser workflows, and backup/restore rehearsal.

## Scope

This is a distribution operations system, not a general ledger, retail POS, or manufacturing suite. This version does not include an online payment gateway or Egyptian Tax Authority integration. Public deployment requires separate HTTPS, database-role, backup, and staging checks.

## Optional private operator console

[Set up the operator console](docs/OPERATOR_CONSOLE.md) to manage company access and manual expiry dates separately from customer workspaces. It is not enabled or exposed by the default local stack.
