# Dafqora independent QA

Run against a **disposable** local staging database only. The test creates synthetic workspaces, users and transactions and leaves them in that database; discard the database after testing. It does not connect to external services, use real records, print credentials or follow HTTP redirects. Python 3.10+ runs it without extra dependencies.

```sh
python3 qa/smoke.py --base-url http://127.0.0.1:8080 \
  --i-am-using-a-disposable-db --json qa-results.json
```

Use `--only-core` on a deliberately pre-purchases/pre-sales build. Full scope runs by default, and any failed or blocked check exits nonzero. JSON records results, not raw responses or credentials.

## Acceptance scopes

- Owner signup and company setup; login and refresh/logout; denied anonymous access.
- Arabic or barcode product search; decimal validation for piece products.
- Role and branch assignments; withdrawn staff access; two-company isolation.
- Concurrent same-action inventory retry creates one movement, a changed payload under the same key is rejected, and an invalid transfer rolls back.
- Purchase order, partial receipt, over-receipt guard, retry deduplication, complete receipt, cost and supplier balance.
- Stock-backed sale, retry protection, cash payment/return, receivable and stock reconciliation.
- Run browser interaction separately as described below. Production infrastructure, database upgrade/recovery in the target environment, performance/fault tolerance and stakeholder acceptance remain independent checks. A passing synthetic smoke run alone is not a production-readiness guarantee.

If Docker is unavailable but executable PostgreSQL binaries, Java, and an isolated
Python environment with `psycopg[binary]` are available, the optional launcher
creates a fresh loopback-only PostgreSQL cluster using a temporary data directory:

```sh
python3 qa/embedded_smoke.py backend/target/<boot-jar>.jar --pg-home /path/to/postgresql --json qa-results.json
```

The launch uses synthetic randomly generated authentication values, distinct
migration and runtime database roles, and removes the temporary cluster on exit.

To additionally check the production Angular build's index, brand icon, stylesheet
and JS over HTTP, and exercise the full API smoke through a same-origin proxy,
pass `--frontend frontend/dist/dafqora/browser`. This checks packaged resources
and transport; it does not replace browser interaction or Docker/nginx validation.


## Chromium browser acceptance

Install Playwright and its Chromium for your normal test environment. You can provide
their paths through `DAFQORA_PLAYWRIGHT_MODULE` and `DAFQORA_CHROMIUM` when
using preinstalled executable paths. Run actual frontend forms with a disposable
database:

```sh
python3 qa/embedded_smoke.py backend/target/<boot-jar>.jar --pg-home /path/to/postgresql \
  --frontend frontend/dist/dafqora/browser --browser-e2e --ui-json qa-ui-results.json
```

The browser test covers real desktop and mobile Chromium interaction on loopback.
It blocks network navigation away from the synthetic test instance. It does not
verify actual devices, all browsers, accessibility compliance or production routing.

## Distributor update (V12–V17)

- `mvn -f backend/pom.xml test`: integration suites including full RLS, sales
  staging/credit, opening import and its collections, cycle counts, and branch
  exports/customer statement. Defaults to disposable PostgreSQL Testcontainers.
  To use precreated disposable PostgreSQL instead, set
  `DAFQORA_TEST_DATABASE_URL` for loopback database `businessos_it` and
  `DAFQORA_TEST_RLS_DATABASE_URL` for a different loopback database
  `businessos_test`, with test-only administrator credentials.
- `npm test`, `npm run typecheck`, and `npm run build` in frontend.
- With the embedded launcher, `--finance` adds four live settlement/
  reconciliation checks. `--upgrade-ui` runs the dedicated Chromium
  user-flow suite separately. Use `--browser-only` for the original browser
  regression and `--browser-e2e` to run smoke plus original desktop/mobile QA.
- `upgrade_restore.py` requires two different packaged JARs (the original V11
  and the latest candidate), PostgreSQL 17 utilities and psycopg. Independently
  restores two copies of a disposable baseline, migrates one, compares exact
  business rows, and checks both the new runtime and untouched old image.
- No QA here accesses live data, production hosting or a real payment account.
