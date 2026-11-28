# ADR 0002: Client idempotency

Status: Accepted (2026-11-26)

## Context
Clients retry after timeouts or 202/503 responses. Without deduplication, a retry creates a second transaction and a second provider call (ADR 0001). The challenge does not require idempotency. It is adopted because the domain is financial and high volume.

## Decision
- `POST /transactions` accepts an optional `Idempotency-Key` header. If present, it must be 1 to 64 characters of printable ASCII (0x21 to 0x7E); otherwise 400. No other format rules. (Character set restricted on 2026-11-28 at the owner's request; see spec D8.)
- The request is fully validated first. An invalid request stores nothing, including the key.
- The key scope is global (one unique constraint on the key column). Keys never expire.
- The key, a SHA-256 hash of the canonical request and the PENDING row are inserted in one atomic statement.
- The hash is computed over validated, canonical values: `accountId`, `type`, `currency`, `amount` at scale 2 (numerically equal amounts give the same hash), and `description` with absent and `null` treated as equal. An empty string `""` is a distinct value.
- Only a violation of the key unique constraint triggers a read of the existing row and a hash comparison. The request that inserted the row is the only one that calls the provider.
- Same key and same hash: return the existing transaction with the status code its current status maps to (spec D2): 201 for EXECUTED/REJECTED, 202 for UNKNOWN/PENDING, 503 for FAILED. No new provider call.
- Same key and a different hash: 409 ProblemDetail `IDEMPOTENCY_KEY_REUSED`.
- After FAILED, the client must use a new key to try again. A repeat with the same key keeps returning 503.
- No key: no deduplication. Each request is a new transaction.

## Alternatives considered
- Mandatory key: safer, but changes the request contract given by the challenge.
- Deduplicate by request content alone: legitimate identical transactions would be merged.
- Check for the key before inserting: two concurrent requests can both pass the check. The unique constraint is the only arbiter.
- Store keys in a separate table or a cache: an extra component with no present need.

## Consequences
- Retries with the same key are safe on our side. This does not guarantee exactly-once execution: an UNKNOWN or PENDING outcome stays uncertain at the provider, and requests without a key are not deduplicated.
- One unique index over a nullable column. PostgreSQL allows multiple NULLs, so keyless requests are unaffected.
- Keys accumulate forever. Retention is out of scope.
