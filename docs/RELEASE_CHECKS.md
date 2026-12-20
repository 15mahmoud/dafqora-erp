# Dafqora 1.0 distributor scope: verification and launch checklist

This handoff contains a closed, usable slice of a distributor ERP. It preserves
the original BusinessOS backend and adds beyond its existing inventory baseline.
All records used for checks were synthetic and all service checks were local.

| Area | Evidence |
|---|---|
| Accounts, company/branch boundaries, catalog, inventory, purchasing and sales | Maven integration tests on PostgreSQL 17 and QA's real HTTP smoke |
| Partial purchase receipt, duplicate writes and payable | Purchase tests and independent HTTP smoke |
| Sale, partial collection, unpaid good-stock return and reconciliation | Sales tests and independent HTTP smoke |
| Catalog bulk creation | Transactional import test with a second-row conflict and proof of rollback |
| Angular | Production build, strict TypeScript, and CSV-preview unit tests |
| Public delivery | Not deployed. Docker daemon, host ingress, public HTTPS, operational monitoring, and real-client acceptance not verified here |

Use the JSON reports under `qa/` for the results of the recorded smoke, backup
restore and browser runs. Build and test commands run with disposable data; never
point the QA harness at real users or a public environment.

Scope exclusions: segregated platform operator and SaaS billing, offline POS,
manufacturing/BOM, full accounting, payment processing, electronic tax filing,
purchase returns/payouts, and cash refunds. Sales are posted and delivered in one
step; deferred or partial sales fulfillment is not implemented. Comparing the
workflow's speed with competitor products requires a separate timed usability
test, not an inference from implementation.

## Local verification recorded on 20 Dec 2026

- 28 Maven tests passed on PostgreSQL 17.12 with JDK 21; the database runs were
  disposable. In the host sandbox the test JVM uses Mockito as an explicit
  Java agent and a dedicated loopback PostgreSQL fixture.
- 16 independent HTTP scenarios passed after building the application, with
  no skips or failures. Cases included two companies, withdrawn branch access,
  concurrent duplicate intake, balance accuracy and rejected overpayment.
- A custom-format PostgreSQL backup of the synthetic tenant data restored to
  a separately named database with matching counts in eight representative
  tables and a matching forced-RLS table count. The restored database booted
  under the production profile with no Flyway password; anonymous API docs
  access was rejected. This did not test the eventual host or its backups.
- Angular production build and strict TypeScript passed. The three CSV parsing
  tests and the stale-session regression test passed. A production-dependency npm advisory audit returned zero
  known vulnerabilities in that audit, not a full application security review.

- 12 independently executed Chromium browser checks passed, no failures or skips. Desktop and Arabic RTL mobile checks cover real entry, onboarding, branch switching, catalog and CSV, stock, purchase receipt, sales, collections, returns, keyboard focus and no uncaught JS errors. Browser coverage is a staged synthetic exercise, not every device/browser.
