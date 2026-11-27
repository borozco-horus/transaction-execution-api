# ADR 0001: Handling unknown provider outcomes

Status: Proposed

## Context
Each transaction causes a side effect at the external provider (balance change). The provider contract (`POST /provider/v1/execute`) shows no idempotency key and no status query endpoint. A network call can fail after the provider applied the change, so our service cannot always know the outcome. The challenge requires persisting the result and never calling the provider for invalid requests. The "no remote call inside a database transaction" rule applies.

## Decision (proposed)
1. Validate the request. Invalid requests are rejected (400/422) without a provider call.
2. Save the transaction as `PENDING` and commit.
3. Call the provider outside any database transaction, with connect and response timeouts.
4. Save the final status in a new transaction:

| Provider result | Status | POST response |
|---|---|---|
| 200 with a valid APPROVED body | `EXECUTED` (store `providerTransactionId`, `balanceAfter`, `executedAt`) | 201 |
| 4xx/5xx with a valid REJECTED body | `REJECTED` (store `code`, `message`; `balanceAfter` null) | 201 |
| 4xx, 5xx or 429 without a valid REJECTED body | `UNKNOWN` | 202 |
| 200 that is not a valid APPROVED body | `UNKNOWN` | 202 |
| Response timeout, connection dropped after sending, unparseable body | `UNKNOWN` | 202 |
| Known not sent (connection refused, DNS failure, client rejected before sending) | `FAILED` | 503 with `id` |
| Process crash or final save fails | stays `PENDING`, uncertain, needs reconciliation | open question |

5. No automatic retry of the provider POST. Without idempotency or a status query, a retry could execute the transaction twice.

## Alternatives considered
- Call the provider inside one database transaction: holds a connection during a remote call, and a rollback after approval loses the record of a real side effect.
- Call the provider first, then save: a crash after approval leaves no local record at all.
- Retry on timeout or 5xx: risks double execution because idempotency is not shown in the contract.
- Transactional outbox with an asynchronous worker: more robust, but adds a worker, scheduling and reconciliation beyond the challenge scope.

## Consequences
- Every provider side effect has a local record (PENDING) before it happens.
- UNKNOWN and stale PENDING rows require reconciliation. This is manual or future work, and it is documented as a limitation.
- Clients must handle 202 (UNKNOWN) and must not blindly resubmit without an `Idempotency-Key` (ADR 0002).
- Two short database transactions per request instead of one. This is acceptable for throughput, and no connection is held during the remote call.
- A circuit breaker could fail fast (FAILED, request not sent) without contradicting this ADR. Adopting one needs a dependency approval.

## Open questions
- What POST returns when the final save fails (spec Q2).
- Does the provider deduplicate, or offer a status query? If so, retries and automatic reconciliation become possible.
