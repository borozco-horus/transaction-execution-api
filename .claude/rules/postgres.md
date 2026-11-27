---
paths:
  - "src/main/java/**/infrastructure/persistence/**"
  - "src/test/java/**/infrastructure/persistence/**"
  - "src/main/resources/db/migration/**"
  - "**/*.sql"
---

# PostgreSQL and persistence rules

- Money columns use `NUMERIC(19,2)`. Never `REAL`, `DOUBLE PRECISION` or `MONEY`.
- A migration that may have been applied anywhere is never edited, renamed or deleted. Change the schema with a new migration.
- Schema changes follow expand, migrate, contract so the previous application version keeps working.
- Uniqueness and integrity live in the database: primary keys, `NOT NULL`, `CHECK` for enumerated status/type/currency, and a unique constraint for the idempotency key (ADR 0002).
- Indexes for `GET /transactions` are exactly those in spec D11. Add another index only with EXPLAIN ANALYZE evidence.
- The final status update includes `WHERE status = 'PENDING'`.
- Timestamps use `TIMESTAMPTZ`.
