---
paths:
  - "src/main/java/**/infrastructure/persistence/**"
  - "src/test/java/**/infrastructure/persistence/**"
  - "src/main/resources/db/migration/**"
  - "**/*.sql"
---

# PostgreSQL and persistence rules

- Money columns use `NUMERIC(p, 2)`. Never `REAL`, `DOUBLE PRECISION` or `MONEY`. The chosen precision defines the technical maximum amount and must match the validation in the spec.
- A migration that may have been applied anywhere is never edited, renamed or deleted. Change the schema with a new migration.
- Schema changes follow expand, migrate, contract so the previous application version keeps working.
- Uniqueness and integrity live in the database: primary keys, `NOT NULL`, `CHECK` for enumerated status/type/currency, and a unique constraint for the idempotency key (ADR 0002).
- Every filter and sort exposed by `GET /transactions` is backed by an index that matches its column order, including the `created_at, id` tiebreaker.
- Timestamps use `TIMESTAMPTZ`.
