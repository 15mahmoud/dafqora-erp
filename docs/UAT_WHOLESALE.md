# Distributor acceptance rehearsal

Run locally or in a private staging environment. Use synthetic data only.
Perform this with the owner, inventory clerk and cashier roles as appropriate.

| Step | Action | Expected |
|---|---|---|
| 1 | Register on a newly created company; add an Arabic-named product and one branch | A company B session cannot read company A records |
| 2 | Use the catalog CSV template and preview a row with a missing SKU and invalid price | Multiple issues appear before saving; reject the entire batch if the server finds a duplicate |
| 3 | Create a purchase order for 100 pieces; receive 60 pieces | Physical stock is 60; the order shows 40 still owed; receiving the same request again adds no stock |
| 4 | Post a sale of 20 pieces at EGP 200 each with no tax | Stock is 40; sale is EGP 4,000 before payments |
| 5 | Record a EGP 2,000 collection; submit the exact operation again | One collection only; EGP 2,000 remains due |
| 6 | Receive back 2 sellable pieces as a sales return | Stock is 42; EGP 1,600 remains due; no refund was made |
| 7 | Review the dashboard and source records, switch languages, open a narrow viewport | Correct branch context; warnings and figures point to the responsible workflow; visual RTL and LTR alignment |
| 8 | Sign out; try a protected operation without a valid session | The action is refused and no record changes |

The monetary values above are deterministic test inputs, not a quotation, real
tax example, or guarantee of business savings. This exercise measures the
current distributor workflow, not staged sales delivery, paid refunds, formal
accounts or offline POS. Record real timings separately using the same trial
script in any competitor tool; do not claim a speed advantage from this checklist.
