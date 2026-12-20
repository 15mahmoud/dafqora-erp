# BusinessOS Documentation Hub

This directory contains the authoritative technical documentation, architectural specifications, Architecture Decision Records (ADRs), and developer onboarding guides for **BusinessOS**.

---

## Directory Organization

```
docs/
├── README.md               # Documentation directory overview (this file)
├── architecture/           # System blueprints, data models, ER diagrams, and workflows
│   └── blueprints/         # Approved architectural blueprints and versioned revisions
├── adr/                    # Architecture Decision Records (ADRs)
│   ├── ADR-001-multi-tenant-isolation-rls-composite-fk.md
│   ├── ADR-002-branch-specific-moving-weighted-average-cost.md
│   └── ADR-003-offline-pos-3-tier-printing-strategy.md
├── api/                    # REST API specifications, DTO contracts, and error schemas
└── runbooks/               # Local environment setup, Docker guides, and testing procedures
```

---

## Documentation Standards

1. **Architecture Decision Records (ADRs):**
   * Any significant architectural change (e.g. database schema changes, security boundary updates, new payment integrations) must be documented in `docs/adr/` using the standard Nygard format (Context, Decision, Consequences).
2. **Deterministic Financial Specifications:**
   * Business math formulas (WAC calculation, blind shift reconciliation, customer AR/AP allocations) must be documented with explicit KaTeX/LaTeX formulas before code implementation.
3. **API Contracts:**
   * All REST endpoints must define request payloads, response DTOs, HTTP status codes, and error payloads in `docs/api/` prior to implementation.
4. **Security & Compliance:**
   * All data privacy rules, tenant isolation policies, and Egyptian tax compliance guidelines are maintained under `docs/architecture/`.
