# ADR 0002: Client idempotency

Status: Proposed

## Context
Clients retry after timeouts or 202/503 responses. Without deduplication, a retry creates a second transaction and a second provider call (ADR 0001). The challenge does not require idempotency. It is proposed because the domain is financial and high volume.

## Decision (proposed)
- `POST /transactions` accepts an optional `Idempotency-Key` header. PROPOSED: 1 to 64 printable ASCII characters; otherwise 400.
- The key is stored on the transaction with a database unique constraint, together with a SHA-256 hash of the canonical request (`accountId`, `type`, `amount` at scale 2, `currency`, `description`).
- The key and PENDING row are inserted in the same committed transaction before the provider call. A concurrent duplicate fails on the unique constraint and never calls the provider.
- Same key and same hash: return the existing transaction with the status code its current status maps to (ADR 0001). No new provider call.
- Same key and a different hash: 409 ProblemDetail, code `IDEMPOTENCY_KEY_REUSED`.
- No key: no deduplication. Each request is a new transaction.

## Alternatives considered
- Mandatory key: safer, but changes the request contract given by the challenge.
- Deduplicate by request content alone: legitimate identical transactions would be merged.
- Store keys in a separate table or a cache: an extra component with no present need.

## Consequences
- Retries with the same key are safe on our side. This does not guarantee exactly-once execution: an UNKNOWN or PENDING outcome stays uncertain at the provider, and requests without a key are not deduplicated.
- One unique index over a nullable column. PostgreSQL allows multiple NULLs, so keyless requests are unaffected.

## Open questions
- Key scope: global, or unique per `accountId`.
- Response when the original is still `PENDING` (spec Q3): return it as-is with 202, or 409.
- Expiry: keep forever, or allow reuse after a retention period.
