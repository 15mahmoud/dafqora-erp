# Branch cash reconciliation and supplier settlement

Finance routes are under `/api/v1/finance`. Company owners and branch managers can inspect and record activity for authorized branches. Only company owners can review a count or reverse a supplier payment. All write operations require a unique `X-Idempotency-Key`; reuse for an identical request is safe, reuse for a different request is rejected.

## Daily reconciliation

1. Read `GET /reconciliations?branchId=…&date=YYYY-MM-DD` for the Cairo business date. Expected cash is the recorded closing cash-drawer balance (opening cash plus all posted movements up to this day's end). Expected noncash is net posted electronic inflows minus outflows within that day, not the bank balance.
2. Use `POST /reconciliations` with `branchId,date,actualCash,actualNonCash,reason`. Actual cash is the nonnegative physical drawer count. Actual noncash is independently observed signed net electronic flow. Enter a reason for a deviation or any recount.
3. `POST /reconciliations/reviews` takes `branchId,date,reason`. The owner reviews a current count and its variance remains visible. A later ledger change makes the count stale, so recount before reviewing again.
4. `GET /reconciliations/history?branchId=…&date=…&page=0&size=50` provides prior counts and owner reviews. They are append-only and store actor, timestamp, amounts, and reason.

No shortage/surplus adjustment is posted to the drawer automatically. Only already recorded payment/drawer events enter expectations. There is no bank sync, cashier-specific drawer closing or forced freeze at midnight.

## Pay a supplier

Use `GET /supplier-payments?branchId=…&supplierId=…` to see branch due and the payments ledger. Use `POST /supplier-payments` with `branchId,supplierId,amount,method,referenceNote`. This records money already paid, with the same existing payment methods as collections. Payment applies to the oldest posted purchase receipt or opening payable first (by posting timestamp). It cannot exceed the branch's liable amount. Cash requires an active default drawer with sufficient recorded funds. It updates cash, supplier balance and allocations together; it does not move money on a provider.

An owner can correct a mistaken posting through `POST /supplier-payments/{id}/reversals` with `branchId,reason`. Only use this when the original payment did not happen or the money has been recovered. The original remains visible, the reversal is recorded now (not backdated), and affected allocations and balances are restored. Reversal does not transfer money back, process refunds, allow partial reversals, support advances, or change transactions in another branch.

Run public API verification on a disposable database only, with `python3 qa/smoke.py --base-url http://127.0.0.1:8080 --i-am-using-a-disposable-db --finance` after migrations.
