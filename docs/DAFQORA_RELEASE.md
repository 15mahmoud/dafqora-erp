# Dafqora / دفقورا
## Scope and release gates

Dafqora is the working brand for the existing BusinessOS checkout. The Windows
source remains untouched. The first product target is a small distributor.
Retail POS and manufacturing are later modules, not claims of this release.

### Product identity

Use an original vector mark and a calm petroleum-blue/ice palette with amber for
exceptions. Arabic is the default with proper RTL and English LTR. A task-driven
homepage should surface work that needs attention, consistent document states,
and searchable lists with the next useful action. Competitor patterns inform the
workflow, not graphics or copy:

- [Modulta](https://modulta.com/en/industries/wholesale): connected stock, orders and customer balances.
- [BricksRep](https://bricks-rep.com/how-it-works): short field workflows and clear collection status.
- [PosMasr](https://posmasr.com/en/manual/online/selling/): primary sales actions visible at point of use.
- [Odoo](https://www.odoo.com/documentation/19.0/applications/inventory_and_mrp/barcode/operations/receipts_deliveries.html): receipt progress and explicit partial receipt decisions.

A preliminary name search is not trademark or domain clearance. Do not assume
registration rights or purchase a domain based on the working name.

### Before production

1. Use a new staging environment and synthetic fixtures. Keep the database and
   Java service private; terminate HTTPS at an approved gateway. Verify that
   only the gateway can reach the upstream, proxy IP assumptions are correct,
   and registration and login are rate-limited. No public operator entry.
2. Give application traffic only the runtime role. Separate migration time from
   runtime, use an approved one-off migration mechanism and remove migration
   credentials from the service. Production profile disables Swagger and
   in-process migration. Test new installs and upgrades against PostgreSQL 17.
3. Use a secrets manager, one origin, and separate production credentials.
   Production health and logs must not reveal tokens or tenant data.
4. Verify client authorization, branch restrictions, two-company isolation,
   idempotency, concurrent stock updates and financial calculations using the
   documented scenario and negative cases. Test Arabic/English, desktop and
   mobile against the backend, not only mock screenshots.
5. Take a backup and restore it to a separate database with sanity checks.
   Put monitoring, incident ownership, contract scope and rollback in place.
   Do not assume that rolling back the app safely rolls back schema changes.
6. Run through an actual stakeholder demo with redacted sample data and agree on
   what is being bought. No implied tax compliance, automated payment, offline
   cashier, formal financial statements, or production availability until proven.

### Public HTTP policy still to verify

The current proxy config is for the disposable loopback setup. Before opening
public traffic, finalize the single-origin HTTPS proxy, a production
Content-Security-Policy against the built Angular assets (including its critical
CSS behavior), and a credible per-IP edge policy at the actual ingress. Confirm
that forwarded client addresses are trusted only when derived at the approved
edge, never from arbitrary caller headers. Public readiness remains gated until
these are exercised in staging.
