# BusinessOS (منظومة إدارة الأعمال)

BusinessOS is an Arabic-first, AI-powered Business Management and Point of Sale (POS) Platform engineered specifically for the Egyptian market (retail shops, grocery stores, supermarkets, and wholesalers).

---

## Technology Stack

* **Backend:** Java 21 LTS, Spring Boot 3.4.x, Spring Data JPA, Spring Security, Hibernate 6.6
* **Build System:** Apache Maven 3.9+
* **Frontend:** Angular 19+ (Standalone Components), TypeScript 5.5+, Tailwind CSS (RTL Logical Properties)
* **Database & Persistence:** PostgreSQL 16/17 with Row-Level Security (RLS) & Composite Foreign Keys
* **Database Migrations:** Flyway
* **Testing:** JUnit 5, Mockito, Testcontainers (with real PostgreSQL instances)
* **AI Integration:** Secure backend semantic gateway (Spring AI / Google Gemini API)

---

## Architectural Principles

1. **Deterministic Financial Logic:** All financial math, pricing, discounts, and tax calculations are strictly executed by Java backend services using `BigDecimal`. The AI assistant is read-only and never performs arithmetic.
2. **Auditable Immutable Ledger:** Inventory is tracked through an append-only `stock_ledger` alongside branch-specific moving weighted average cost (WAC).
3. **Multi-Tenant Isolation by Design:** Enforced through a dual-gate architecture: PostgreSQL Row-Level Security (RLS) policies and composite relational foreign keys on `(tenant_id, id)`.
4. **Offline-Resilient POS:** Angular PWA client supports local catalog caching (IndexedDB), idempotent offline checkout queues (UUIDv7), and a 3-tier thermal printing strategy (CSS print, silent local bridge, serial).

---

## Workspace Layout

```
BusinessOS/
├── backend/          # Spring Boot modular monolith service
├── frontend/         # Angular Arabic RTL POS & Backoffice SPA
├── docs/             # Architecture Decision Records (ADRs) & blueprints
├── infra/            # Docker Compose & local environment configurations
├── .editorconfig     # Uniform formatting rules (UTF-8, LF)
├── .gitignore        # Root Git exclusions (secrets, build outputs, IDE state)
└── README.md         # Project overview
```

---

## Getting Started

Refer to [`docs/README.md`](docs/README.md) for detailed architectural blueprints, setup prerequisites, and development workflows.

## Dafqora release work

Dafqora / دفقورا is the release working name for this BusinessOS source. See
[readiness and launch gates](docs/DAFQORA_RELEASE.md). The earlier sections are
a blueprint, not a feature availability list. The operational distributor slice
is separate from future offline POS, manufacturing, full accounting, SaaS billing,
and AI modules.

For an isolated local evaluation: copy `.env.example` to `.env`, set
three distinct non-empty PostgreSQL passwords and a base64-encoded random JWT
secret (at least 32 random bytes), then run `docker compose up --build`. The
web entry point is `http://127.0.0.1:8095/`. Start with a synthetic company; do
not import real data into an unverified environment. The Docker Compose stack
is configured for local evaluation, not public publishing. Do not reuse its
database volume or role setup for another app.

On Windows, `start-local.ps1` is a convenience for the same local stack. It only
creates a new `.env` if absent, then validates Compose and launches it in the
foreground. Use Docker Desktop with Linux containers and inspect the Compose logs
for readiness. A successful smoke run against embedded PostgreSQL does not
certify this Docker setup or make it ready to expose publicly.
