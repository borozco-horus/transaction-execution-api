# ADR 0001: Handling unknown provider outcomes

Status: Accepted (2026-11-26)

## Context
Each transaction causes a side effect at the external provider (balance change). The provider contract (`POST /provider/v1/execute`) shows no idempotency key and no status query endpoint. A network call can fail after the provider applied the change, so our service cannot always know the outcome. The challenge requires persisting the result and never calling the provider for invalid requests. The "no remote call inside a database transaction" rule applies.

## Decision
1. Validate the request. Invalid requests are rejected (400/422) without a provider call.
2. Insert the transaction as `PENDING` in one atomic statement and commit (with the idempotency key, ADR 0002).
3. Only the request that inserted the row calls the provider, outside any database transaction, with configurable timeouts (2 s connect, 5 s response; unmeasured assumption).
4. Store the final status with an update applied only while the row is still `PENDING`:

| Provider result | Status | POST response |
|---|---|---|
| Valid APPROVED (spec D6) | `EXECUTED` (store `providerTransactionId`, `balanceAfter`, `executedAt`) | 201 |
| Valid REJECTED (spec D6; `\u0000` removed, then `code` and `message` truncated to 64/512 code points) | `REJECTED` (`balanceAfter` null) | 201 |
| 4xx/5xx/429 without a valid REJECTED body | `UNKNOWN` | 202 |
| 200 that is not a valid APPROVED (including a `transactionId` with `\u0000`), or any other 2xx | `UNKNOWN` | 202 |
| Any 3xx (redirects are never followed) | `UNKNOWN` | 202 |
| REJECTED whose `code` is blank after removing `\u0000` | `UNKNOWN` | 202 |
| Response timeout, dropped connection, unparseable body | `UNKNOWN` | 202 |
| Proven not sent with the chosen client (candidates: connection refused, DNS failure, connect timeout) | `FAILED` | 503 `PROVIDER_NOT_REACHED` with `transactionId` |
| Call rejected before sending by the adapter's concurrency limit or open circuit (spec D14, added 2026-11-29) | `FAILED` | 503 `PROVIDER_NOT_REACHED` with `transactionId` |
| Any doubt about whether the request left | `UNKNOWN` | 202 |
| Final save fails | stays `PENDING`; one log line with internal id, outcome, provider id if any; no bodies, no `accountId` | 202 with `PENDING` |
| Final conditional update matches no row | nothing overwritten; row re-read; anomaly logged | per persisted status (spec D2); 202 `PENDING` if the re-read fails or the row is still PENDING |
| Process crash before the final save | stays `PENDING`, needs reconciliation | none |

5. No automatic retry of the provider POST in any case, `FAILED` included. Retries built into the HTTP client are disabled, or a test proves there are none. Redirects are not followed.

## Amendment 2026-11-29: provider protection
Requested by the owner after a senior review. The provider adapter now limits the calls in flight and has a circuit breaker (spec D14). Both act before the request is sent, so a rejected call is the one case where "not sent" needs no proof with the HTTP client: it maps to `FAILED`, as in the table above. Nothing changes for a call that is sent, and there is still no retry. A half-open circuit sends a few real transactions as probes; each is a normal single attempt with its own PENDING row.
- Why in the adapter: the use case keeps one rule, "the provider answered, did not answer, or was not reached". How the adapter decides not to call is an infrastructure concern.
- Why the row is still inserted and marked `FAILED`: the PENDING insert happens before the adapter is asked (decision 2), so every attempt keeps its record, and the client gets the same 503 it already handles.
- Why a concurrency limit: the response timeout is 5 s. Without a limit, a slow provider holds one server thread per `POST` until every thread is busy and queries stop too.
- Cost: while the circuit is open, valid transactions are refused with 503 and leave `FAILED` rows. A client that sent an `Idempotency-Key` needs a new key to try again (ADR 0002).

## Alternatives considered
- Call the provider inside one database transaction: holds a connection during a remote call, and a rollback after approval loses the record of a real side effect.
- Call the provider first, then save: a crash after approval leaves no local record at all.
- Retry on timeout or 5xx: risks double execution because idempotency is not shown in the contract.
- Retry only proven-not-sent failures: safe in theory, but depends on the classification being exact. Rejected to keep a single attempt per transaction.
- Transactional outbox with an asynchronous worker: more robust, but adds a worker, scheduling and reconciliation beyond the challenge scope.

## Consequences
- Every provider side effect has a local record (PENDING) before it happens.
- UNKNOWN and stale PENDING rows require manual reconciliation, documented as a limitation. The log line in a final-save failure helps but does not replace persistence.
- Clients must handle 202 and must not resubmit without an `Idempotency-Key` (ADR 0002).
- Two short database writes per request. No connection is held during the remote call.
- The challenge values retries (R15). The README must explain why none are used.

## Open questions
- Does the provider deduplicate, or offer a status query? If so, retries and automatic reconciliation become possible.
