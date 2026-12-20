# Dafqora Distributor Edition: pilot, cutover and rollback

This release runs on a separate local Docker stack at 127.0.0.1:8096. It never points at the previous installation's database. Evaluations use synthetic files. Do not overwrite or delete the previous Docker volume.

## Set up and prove a high-value pilot first

1. Confirm one branch, the owner plus assigned warehouse/manager roles, who signs off stock counts, and the cutover time in Cairo. Name the source of truth during transition.
2. Export a private source backup. Separate item master, stock per branch in base units, receivables and payables with stable references and due dates where available, and identify still-open delivery or receipt commitments. Save Excel sheets as UTF-8 CSV to the templates. Verify real closing stock and independently reconcile opening debts. Do not invent a cost or a due date; flag uncertain rows for the owner.
3. Create the companies/branches and catalog/customer/supplier records. Only the owner can commit the one opening batch per branch. Review the selected branch, template, aliases/codes, quantities, stock valuation and total payable/receivable. The write is atomic and the server revalidates after client preview; duplicates or failures must not cause silent fallback. Known scope: max 5,000 stock rows and 2,000 rows each for receivables and payables, one opening batch per branch. Test workloads similar to the real client; a limit is not a performance promise.
4. Walk through purchase 100 / receive 60, order without posting delivery, deliver in two batches, collect partially, pay one supplier, run a periodic count and simulate a shortage. Confirm opening collections do not count as new sales; verify that credit, permissions and branches behave as intended. Old unshipped orders and taxes must be handled separately; neither is imported as an opening sale.
5. Test an invalid duplicate SKU, two simultaneous counting actions and a denied branch, retry a lost network response with the same request, and verify different intentional installments can both post.
6. Compare independently recorded balances and audit trail at close. Keep a controlled trial or defer migration unless the owner signs off all differences. A temporary parallel check must not charge a customer or double-post a tax record. Keep tax workflows with the existing system until a verified integration is in place.

## Operational limits to tell the client

- Delivery orders do not reserve stock. Only confirmation deducts stock and creates a collectible amount. This release does not implement order cancellation/re-planning, a bank connection, automated withholding, formal cash refund workflows, full ledgers, or Egyptian tax e-invoicing/receipts.
- Carton conversions and customer base-unit prices support sales only. Opening imports and delivery confirmation use the base stock unit. Lot/expiry workflows are not included.
- Credit exposure is per customer/branch; includes outstanding and ordered commitments. Owners set the limit. An over-limit override requires an authorized manager/owner and a reason.
- Reconciliation compares the physical cash drawer to the recorded closing balance and the entered noncash figure to net recorded electronic activity in that Cairo date. It is not automatic bank reconciliation. A difference is auditable rather than silently adjusted. Owner reversal of supplier payment preserves originals.
- The JSON export is branch operating reports with tenant-wide product/party reference lists; it is not a full database backup, may contain private business information and is capped. Choose recent dates for large history. Never send exports to a third party without authorization.
- HTTPS, target host, restore permissions, monitoring and external security review remain separate deployment gates.

## Back up and restore intentionally

- For real data, use the database/hosting service's encrypted storage and scheduled snapshots. Restrict access and verify the retention/restore policy with the owner. A raw database backup contains account credentials in hashed form and business records; it is sensitive.
- For local Windows Docker, use a directory dedicated to sensitive backups. In the correct release directory, confirm `docker compose ps` identifies the intended stack. A portable custom-format dump can be created inside its PostgreSQL container, copied to the authorized local destination, and verified. Run commands separately to check their exit results:

      docker compose exec -T postgres pg_dump -U dafqora_admin -d businessos_dev -Fc -f /tmp/dafqora-export.dump
      docker compose cp postgres:/tmp/dafqora-export.dump .\dafqora-export.dump
      docker compose exec -T postgres pg_restore --list /tmp/dafqora-export.dump

  Move the copied backup to the agreed restricted storage. Do not put database backups or .env into Git, ZIP releases, or chat attachments.
- Restore into a clean, isolated database with the expected app/migration role separation, never over the active database. Check Flyway schema history and compare stock quantities/cost, amounts due, cash and movements to the source snapshot. Test role isolation and sign-off. Retain the untouched pre-upgrade restore image.
- Rollback means repointing to an independently verified prior state and reconciling writes after the change window. Do not reverse Flyway manually or try to restore over the live volume. The disposable upgrade rehearsal script is [qa/upgrade_restore.py](../qa/upgrade_restore.py); test data only.
- The customer statement is an operational report per branch. It includes opening customer references and delivered sales net of returns, amounts collected and remaining due. The due date is shown for dated opening debts; the core sales form does not assign a separate due date. A browser can print it or save it as PDF. This is not a tax invoice.
- Corrections to opening-customer receipts and cancellation of an opening import are not self-service in this version. Verify the preview and branch on a copy before confirming an irreversible batch; ask support for an audited correction rather than deleting or manipulating historic records.
