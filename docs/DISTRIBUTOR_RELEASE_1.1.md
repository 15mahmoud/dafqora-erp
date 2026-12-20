# Dafqora 1.1 — Distributor local acceptance, 20 December 2026

Use port 8096 locally; this release is isolated from the original 8095 stack. Run only against
synthetic data first. See the built-in Arabic guide or the printed copy.

## Verified evidence

| Check | Result |
|---|---:|
| Java unit and PostgreSQL integration, 17 Flyway migrations | 39 passed |
| Independent real HTTP/API checks (core plus finance) | 20 passed |
| Original desktop/mobile Chromium regression | 12 passed |
| Distributor upgrade Chromium workflows | 12 passed |
| Angular unit tests plus strict/AOT production build | 6 passed + build |
| Custom-format backup, restores, v11→v17 and prior-version startup | Passed |

See `qa/evidence` for individual check lists and artifact hashes. Suites overlap,
so their counts are reported separately, not as independent coverage percentages.
A separate synthetic stress run imported 5,000 SKUs inside the configured limit;
its roughly 22-second local run includes seeding, preview and commit, and is
not a performance SLA.

Observed defects corrected in this candidate: storage width for imported receivable
allocation labels, missing opening-balance preview totals in the browser, and incorrect
reuse of successful idempotency keys for a second intentional equal-quantity delivery.
The latter is explicitly exercised by the browser. Counts and automated tests do not
guarantee absence of all errors.

The checked rollout was on a disposable PostgreSQL 17.12 instance, Java 21,
and same-origin Chromium with synthetic customers. The UI and source are included;
the Spring executable is built from source and the candidate hash is provided
as test evidence. The update did not replace the original data or publish any site.
Before public release, validate the Docker and hosting setup on the target,
HTTPS, operator management, backups and monitoring there, and perform a signed-off
customer acceptance trial. No financial licensing/tax integration is asserted.

## Optional operator extension
See [the operator console guide](OPERATOR_CONSOLE.md) for private local setup,
migration V18, scoped database access, and separate activation controls.
