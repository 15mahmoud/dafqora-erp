# BusinessOS – Technical Blueprint

**Version:** 1.3.1 – Consolidated  
**Status:** Approved Architectural Baseline  
**Product:** Arabic-first Business Management SaaS  
**Initial Market:** Egypt

## 1. Product Vision

BusinessOS is a multi-tenant business management platform designed initially for retail businesses, shops, supermarkets, and wholesale traders.

The platform provides operational management for:
- Point of Sale (POS).
- Products and inventory.
- Purchasing and suppliers.
- Cash management.
- Customer and supplier balances.
- Operational reporting.
- Read-only AI-assisted business insights.

The user interface will be Arabic-first with full RTL support.

## 2. Technology Stack

| Layer | Technology |
|---|---|
| Backend | Java 21 + Spring Boot |
| Build | Maven |
| Frontend | Angular + TypeScript |
| Database | PostgreSQL |
| Database migrations | Flyway |
| Backend testing | JUnit + Testcontainers |
| AI integration | Google Gemini API through backend gateway |
| Local infrastructure | Docker |
| Client offline storage | IndexedDB |

Use supported stable versions compatible with Java 21. Do not downgrade the selected technology stack without an explicit architectural decision.

## 3. Architecture

- Start with a Modular Monolith.
- Keep business modules separated by clear boundaries.
- Use REST APIs between frontend and backend.
- Keep business rules and financial calculations inside the backend.
- PostgreSQL is the source of truth for persisted business data.
- Use database transactions for operations that affect multiple records.
- Avoid premature microservices and unnecessary infrastructure complexity.

## 4. Multi-Tenancy and Data Isolation

BusinessOS is a multi-tenant SaaS application.

Mandatory rules:

1. Every tenant-owned record must be associated with a tenant.
2. Use composite foreign keys involving `(tenant_id, id)` to prevent cross-tenant relationships.
3. Never rely on application filtering alone for tenant isolation.
4. Implement PostgreSQL Row-Level Security (RLS).
5. Establish tenant context transaction-locally using `SET LOCAL` within the database transaction.
6. Include restrictive tenant policies alongside applicable permissive policies.
7. Ensure tenant context cannot leak between pooled database connections after COMMIT or ROLLBACK.
8. Test cross-tenant access attempts explicitly.

Tenant isolation is a security invariant, not an optional feature.

## 5. Branch and Inventory Architecture

Inventory must be tracked independently for each branch.

Mandatory rules:

- Maintain branch-specific stock balances.
- Maintain branch-specific inventory costing.
- Use Moving Weighted Average Cost (WAC) per branch.
- Stock movements must be recorded through an auditable inventory movement history.
- Do not allow the frontend or AI assistant to directly modify calculated stock or costing values.
- Handle purchases, sales, returns, adjustments, and spoilage through explicit inventory operations.
- Define and test the behavior of negative stock and its impact on WAC and COGS.

Concurrency requirements:

- Protect stock balance updates using appropriate database locking.
- Handle the case where a branch stock balance row does not exist yet.
- Use insert-on-conflict followed by row locking where appropriate.
- Include tenant keys in relevant operations.
- Acquire locks in a consistent order to reduce deadlocks.

## 6. Financial and Cash Management Architecture

Separate actual cash movements from operational and accounting events.

Mandatory rules:

- Unpaid purchases must not be treated as cash outflows.
- Internal transfers between cash accounts must not be counted as business income or expenses.
- Record actual payment and receipt events explicitly.
- Use a consistent ledger as the source of truth for financial movements.
- Cached balances are derived values and must remain reconcilable with the underlying records.
- Use atomic database transactions for related financial operations.
- Protect concurrent balance updates with appropriate locking.

### Customer and Supplier Balances

- Payment records are the single source of truth for actual payments.
- Payment allocations link payments to invoices or other obligations.
- Allocations must not duplicate the underlying payment amount.
- Distinguish outstanding obligations from unallocated customer or supplier credit.
- Support partial payments, advances, refunds, and payment allocations.
- Ensure balances can be reconciled against the underlying transactions.

Do not treat an allocation as a second financial movement.

## 7. Returns, Stock Adjustments and COGS

The system must explicitly handle:

- Sales returns.
- Purchase returns.
- Spoilage and damaged goods.
- Stock adjustments.
- Negative stock scenarios.
- Cost of Goods Sold (COGS) calculations.
- Cost variance caused by returns or inventory corrections.

All these operations must preserve inventory and financial consistency.

## 8. Tax Configuration

- Tax rules must be configurable.
- Tax configuration changes must be versioned.
- Historical transactions must retain the tax configuration applicable when they were recorded.
- Tax calculations must be deterministic.
- Tax compliance and local requirements must be reviewed with a qualified Egyptian tax/accounting professional before production use.

## 9. POS and Offline Operation

The POS module must support:

- Product lookup and barcode-based workflows.
- Sales transactions.
- Cash and other configured payment methods.
- Receipt generation.
- Thermal printer integration.

Offline requirements:

- Use IndexedDB for local transaction storage.
- Maintain a synchronization queue.
- Support retryable synchronization.
- Protect against duplicate transaction submission.
- Define clear conflict handling and server-side validation.
- The server remains authoritative for final business records.

## 10. AI Assistant

Gemini integration must go through a secure backend gateway.

MVP AI capabilities:

- Read-only business data analysis.
- Natural-language questions about permitted business information.
- Summaries and explanations of operational reports.

Security and correctness:

- Never expose API keys to the frontend.
- Enforce tenant authorization before retrieving context.
- Do not let AI execute direct SQL or mutate financial or inventory records.
- Treat AI output as advisory, not authoritative.
- All calculations and business rules remain deterministic backend logic.

## 11. MVP Scope

Initial implementation scope:

1. Tenant and user foundation.
2. Branch management.
3. Product catalog.
4. POS.
5. Inventory movements and branch-specific WAC.
6. Basic purchasing and suppliers.
7. Cash management.
8. Customer and supplier balances.
9. Operational reports.
10. Read-only AI assistant.
11. Offline POS foundations.

Implement incrementally, with automated tests for critical business rules.

## 12. Deferred Features

Do not include these in the initial MVP unless separately approved:

- Full double-entry General Ledger.
- Complex automated replenishment.
- Electronic invoice signing and advanced tax integrations.
- Loyalty programs.
- Three-way purchasing reconciliation.
- Autonomous AI financial or inventory adjustments.
- Premature microservices architecture.

## 13. Testing and Quality Requirements

Testing must cover:

- Tenant isolation and cross-tenant access.
- Composite foreign key integrity.
- RLS behavior.
- Transaction rollback.
- Concurrent stock updates.
- Missing stock balance row creation.
- WAC calculations.
- Sales, returns, and COGS.
- Payment allocation and outstanding balances.
- Cash reconciliation.
- Offline synchronization and duplicate submissions.

Use JUnit and Testcontainers for integration testing with PostgreSQL.

## 14. Engineering Rules

- Never trust client-submitted calculated totals or balances.
- Never use floating-point arithmetic for monetary calculations; use appropriate decimal types.
- Use database constraints in addition to application validation.
- Use Flyway for schema migrations.
- Do not modify production-like data through ad hoc scripts.
- Do not store secrets in Git.
- Do not introduce new architectural dependencies without justification.
- Every important architectural change must be documented as an Architecture Decision Record (ADR).

## 15. Implementation Strategy

Build the system incrementally.

Before implementing each module:
1. Define its responsibilities and boundaries.
2. Define its database model and constraints.
3. Define its API contract.
4. Define its authorization requirements.
5. Define its tests.
6. Implement and verify it before moving to the next module.

Security, tenant isolation, data integrity, and financial correctness take priority over implementation speed.

This document is the architectural baseline for BusinessOS. Any change to its mandatory principles requires an explicit, documented architectural decision.
