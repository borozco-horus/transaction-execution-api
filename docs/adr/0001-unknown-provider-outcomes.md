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
| Proven not sent with the chosen client: connection refused, DNS failure and, since 2026-11-29, connect timeout (amendment below) | `FAILED` | 503 `PROVIDER_NOT_REACHED` with `transactionId` |
| Call rejected before sending by the adapter's concurrency limit or open circuit (spec D14, added 2026-11-29) | `FAILED` | 503 `PROVIDER_NOT_REACHED` with `transactionId` |
| Any doubt about whether the request left | `UNKNOWN` | 202 |
| Final save fails | stays `PENDING`; one log line with internal id, outcome, provider id if any; no bodies, no `accountId` | 202 with `PENDING` |
| Final conditional update matches no row | nothing overwritten; row re-read; anomaly logged | per persisted status (spec D2); 202 `PENDING` if the re-read fails or the row is still PENDING |
| Process crash before the final save | stays `PENDING`, needs reconciliation | none |

5. No automatic retry of the provider POST in any case, `FAILED` included. Retries built into the HTTP client are disabled, or a test proves there are none. Redirects are not followed. (Amended 2026-11-29 below: a call proven not sent is retried within bounds; a request that may have been sent is still never retried.)

## Amendment 2026-11-29: provider protection
Requested by the owner after a senior review. The provider adapter now limits the calls in flight and has a circuit breaker (spec D14). Both act before the request is sent, so a rejected call is the one case where "not sent" needs no proof with the HTTP client: it maps to `FAILED`, as in the table above. Nothing changes for a call that is sent, and there is still no retry. A half-open circuit sends a few real transactions as probes; each is a normal single attempt with its own PENDING row.
- Why in the adapter: the use case keeps one rule, "the provider answered, did not answer, or was not reached". How the adapter decides not to call is an infrastructure concern.
- Why the row is still inserted and marked `FAILED`: the PENDING insert happens before the adapter is asked (decision 2), so every attempt keeps its record, and the client gets the same 503 it already handles.
- Why a concurrency limit: the response timeout is 5 s. Without a limit, a slow provider holds one server thread per `POST` until every thread is busy and queries stop too.
- Cost: while the circuit is open, valid transactions are refused with 503 and leave `FAILED` rows. A client that sent an `Idempotency-Key` needs a new key to try again (ADR 0002).

## Amendment 2026-11-29: connect timeout and retry of calls proven not sent
Requested by the owner after the final review. Two changes, both limited to calls where no request byte left.
- **A connect timeout is `FAILED`, not `UNKNOWN`.** The first version kept it `UNKNOWN` because it had no deterministic test. A probe with the chosen client (JDK `HttpClient`, JDK 25) against a listening socket with a full accept queue shows a `HttpConnectTimeoutException` caused by a `ConnectException`. The client uses that type only while the TCP connection is not established, also when the response timeout expires before the connection exists; a timeout after the connection exists is a plain `HttpTimeoutException` and stays `UNKNOWN`. Without a connection nothing was sent, so `FAILED` is proven (spec D6, AC 66). The probe used plain HTTP; a TLS handshake carries no HTTP request either, but that path was not probed.
- **Bounded retry inside the adapter (spec D19).** This reverses the alternative "Retry only proven-not-sent failures" that was rejected below. It was rejected because it depends on the classification being exact; the classification is now pinned by tests for the three causes, and everything else still ends the call at once. At most 2 retries with a short backoff and jitter, no retry unless it can fail again within half of the response timeout, one circuit permission per attempt, and no retry for a call rejected by the limit or the circuit. Decision 5 still holds for every request that may have been sent: a response timeout, a dropped connection and any response are single attempts.
- One attempt is one `send` of the JDK client. After a refused connection the JDK client tries the TCP connection once more by itself before any request is written (seen in its debug log; `jdk.httpclient.disableRetryConnect` is left at its default), so 3 attempts can be more than 3 TCP connection attempts. None of them carries a request.
- Cost: a call to a provider that refuses connections takes about 0.3 s longer before it fails, and records 3 breaker failures instead of 1, so the circuit opens after fewer calls.
- A `FAILED` transaction can also be re-attempted later by replaying its `Idempotency-Key` (ADR 0002 amendment, spec D20).

## Alternatives considered
- Call the provider inside one database transaction: holds a connection during a remote call, and a rollback after approval loses the record of a real side effect.
- Call the provider first, then save: a crash after approval leaves no local record at all.
- Retry on timeout or 5xx: risks double execution because idempotency is not shown in the contract.
- Retry only proven-not-sent failures: safe in theory, but depends on the classification being exact. Rejected at first to keep a single attempt per transaction; adopted with bounds on 2026-11-29 (amendment above).
- Transactional outbox with an asynchronous worker: more robust, but adds a worker, scheduling and reconciliation beyond the challenge scope.

## Consequences
- Every provider side effect has a local record (PENDING) before it happens.
- UNKNOWN and stale PENDING rows require manual reconciliation, documented as a limitation. The log line in a final-save failure helps but does not replace persistence.
- Clients must handle 202 and must not resubmit without an `Idempotency-Key` (ADR 0002).
- Two short database writes per request. No connection is held during the remote call.
- The challenge values retries (R15). The README must explain why a request that may have been sent is never retried.

## Open questions
- Does the provider deduplicate, or offer a status query? If so, retries and automatic reconciliation become possible.
