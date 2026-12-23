# Spec: Transaction Execution

Labels: **REQUIREMENT** = stated by the challenge. **ASSUMPTION** = our reading where the challenge is silent, not measured. **DECISION** = accepted by the owner on 2026-11-26. **PENDING** = not decided.

## 1. Requirements

- R1 REQUIREMENT: `POST /transactions` accepts `accountId`, `type`, `amount`, `currency`, `description`.
- R2 REQUIREMENT: `type` is `CREDIT` or `DEBIT`.
- R3 REQUIREMENT: Flow is validate input, apply business rules, call the provider, persist the result including the provider balance, and return the transaction with its status.
- R4 REQUIREMENT: The response includes `id`, `accountId`, `type`, `amount`, `currency`, `description`, `status`, `providerTransactionId`, `balanceAfter`, `createdAt`.
- R5 REQUIREMENT: `amount` must be greater than 1.00. An amount of 1.00 or less is rejected.
- R6 REQUIREMENT: A `DEBIT` amount must not exceed 10000.00. 10000.00 is allowed. `CREDIT` has no business maximum.
- R7 REQUIREMENT: Only `MXN` is accepted.
- R8 REQUIREMENT: R5 to R7 run before the provider call. An invalid request never calls the provider and returns a descriptive error.
- R9 REQUIREMENT: The provider is `POST /provider/v1/execute` with `accountId`, `type`, `amount`, `currency`. A 200 returns `transactionId`, `status: APPROVED`, `balance`, `executedAt`. A 4xx/5xx returns `status: REJECTED`, `code`, `message`. Both outcomes are reflected in the persisted transaction.
- R10 REQUIREMENT: The provider is mocked (tool of our choice) and the HTTP client is decoupled from the domain.
- R11 REQUIREMENT: `GET /transactions` returns stored transactions with optional `accountId`, `status`, `type`, `page`, `limit`. Filters and pagination are valued.
- R12 REQUIREMENT: At least unit tests, including tests with a mocked provider.
- R13 REQUIREMENT: Deliverables are a Git repository, a README with run instructions and design decisions (including the persistence justification), and a note on AI usage.
- R14 REQUIREMENT (context): High volume, millions of transactions per day. Design must consider scalability and performance.
- R15 REQUIREMENT (valued, not mandatory): Timeouts, retries and circuit breaker toward the provider. A request that may have been sent is never retried (D9); only a call proven not sent is retried, with a bound (D19); the README must justify it. Timeouts are A6; the circuit breaker and a concurrency limit are D14.

## 2. Non-goals
- Balance or account management. The provider owns balances and locks.
- Authentication and authorization (known limitation, documented in README).
- Currency conversion or multiple currencies.
- Automatic reconciliation of UNKNOWN/PENDING transactions (manual or future work).
- Automatic retries of a provider request that may have been sent. Only a call proven not sent is retried (D19).
- Messaging, a separate read model or event sourcing, microservices, Kubernetes manifests. Commands and queries are separated in code only, over the same table (ADR 0004, 2026-12-07).

## 3. Input and data constraints
- A1 DECISION: `amount` scale is evaluated after stripping trailing zeros and never rounded. `10.000` is valid (stored as 10.00), `10.001` is invalid.
- A2 DECISION: Money columns are `NUMERIC(19,2)`. The technical range of `amount` is up to 99999999999999999.99.
- A3 DECISION: `accountId` is required, non-blank, at most 64 characters. These rules are owned by the domain (D13). `description` is optional, at most 255 characters. An absent `description` and `null` are equivalent. An empty string `""` is kept as is and is distinct from `null`, including for the idempotency hash.
- A4 ASSUMPTION: The provider mock is the only provider. Its URL and timeouts are configuration.
- A5 DECISION: `amount` is sent to the provider as a JSON number with scale 2.
- A6 ASSUMPTION (not measured): provider connect timeout 2 s, response timeout 5 s, both configurable. Properties: `transactions.provider.base-url` (required, absolute `http` or `https` URL that must have a host; set from `PROVIDER_BASE_URL`), `transactions.provider.connect-timeout` (default `2s`) and `transactions.provider.response-timeout` (default `5s`), both positive. The application does not start if any of them is invalid.
- A7 DECISION: `createdAt` and `executedAt` are truncated (not rounded) to microseconds.
- A8 DECISION: Unknown JSON fields in the request are rejected (400). Unknown fields in provider responses are ignored.
- A9 DECISION: The idempotency request hash (ADR 0002) is SHA-256 over the canonical fields in the order `accountId`, `type`, `amount`, `currency`, `description`. Each field is written as its UTF-8 byte length (4-byte big-endian signed integer) followed by its UTF-8 bytes; `amount` is the plain string at scale 2 (`1500.00`); a `null` `description` is written as length -1 with no bytes, so it differs from `""`. The hash is stored as `BYTEA` of exactly 32 bytes. The key column is `VARCHAR(64)` with a unique constraint; key and hash are both null or both set. Keys never expire, so this encoding must not change while stored keys exist.

## 4. Decisions (Accepted)
- D1 Statuses: `PENDING`, `EXECUTED`, `REJECTED`, `UNKNOWN`, `FAILED`. Flow and mapping in ADR 0001.
- D2 POST response codes: `201` for EXECUTED and REJECTED. `202` for UNKNOWN and PENDING. `503` for FAILED as ProblemDetail with `code` `PROVIDER_NOT_REACHED` and property `transactionId`. Database unavailable before the PENDING insert: `503` with `code` `SERVICE_UNAVAILABLE` and no id. Only a `DataAccessResourceFailureException` counts as unavailable; any other unexpected error is `500` with `code` `INTERNAL_ERROR`, without stack trace or internal messages.
- D3 Errors as RFC 9457 ProblemDetail with a stable `code`:
  - `422` only for R5 to R7: `AMOUNT_TOO_LOW`, `DEBIT_LIMIT_EXCEEDED`, `UNSUPPORTED_CURRENCY`. Currency is compared exactly, so `mxn` is 422.
  - The domain checks scale (A1), then technical range (A2, on the absolute value), then R5 (minimum), then R6 (DEBIT maximum), then R7 (currency) and returns the first violation, so `0.001` `USD` is `INVALID_AMOUNT_SCALE`, `-1E+30` is `AMOUNT_OUT_OF_RANGE` and `0.50` `USD` is `AMOUNT_TOO_LOW`. `MXN ` with a trailing space is not trimmed and is `UNSUPPORTED_CURRENCY`.
  - `400` for everything else in the request: malformed JSON, missing or blank required fields, wrong types, invalid enum values (including lowercase `credit`), unknown fields (A8), scale (A1, `INVALID_AMOUNT_SCALE`), technical range (A2, `AMOUNT_OUT_OF_RANGE`), lengths (A3), a `\u0000` character in any request body string, invalid `Idempotency-Key`, invalid query parameters (D7).
  - Request body codes for `400`: `MALFORMED_REQUEST` (empty body, unparseable JSON, a body that is not a JSON object, duplicate keys), `UNKNOWN_FIELD` (A8), `INVALID_FIELD_VALUE` (wrong JSON type or invalid enum value), `MISSING_FIELD` (required field absent, `null` or blank; for `type` only absent or `null`, while an empty or blank `type` is `INVALID_FIELD_VALUE`) and `FIELD_TOO_LONG` (A3: `accountId` over 64 or `description` over 255 Unicode code points, as `VARCHAR` counts them). All but `MALFORMED_REQUEST` carry a `field` property with the field name, truncated to 64 characters. No response echoes the received value or a parser message.
  - Enum values such as `type` are compared exactly: no case folding and no trimming of whitespace or control characters, so ` CREDIT`, `CREDIT ` and `\u0000CREDIT` are `INVALID_FIELD_VALUE`.
  - No type coercion in any field: a JSON string is not accepted as a number, and a number or boolean is not accepted as a string or an enum.
  - A request whose `Content-Type` is not JSON returns `415` as ProblemDetail (`application/problem+json`) with `code` `UNSUPPORTED_MEDIA_TYPE`.
  - `409` `IDEMPOTENCY_KEY_REUSED` (ADR 0002).
  - The request is fully validated before any idempotency lookup or insert.
- D4 Response fields: R4 plus `executedAt`, `rejectionCode`, `rejectionMessage`. `providerTransactionId`, `balanceAfter` and `executedAt` are non-null only for EXECUTED. `rejectionCode` is non-null only for REJECTED. All others are `null`.
- D5 `createdAt` is set locally at the PENDING insert. `executedAt` comes from the provider. Both are stored separately (A7).
- D6 Provider classification:
  - Valid APPROVED: HTTP 200, `status` = `APPROVED`, `transactionId` a non-blank string of at most 128 Unicode code points (as `VARCHAR(128)` counts them) without `\u0000`, `balance` representable in `NUMERIC(19,2)` without rounding, `executedAt` a valid ISO-8601 instant. Any other 200, or any other 2xx, is UNKNOWN. Redirects are never followed; any 3xx is UNKNOWN.
  - Valid REJECTED: HTTP 4xx or 5xx (429 included), `status` = `REJECTED`, `code` a non-blank string. `message` is optional (absent or `null`); if present it must be a string, otherwise the response is UNKNOWN. `\u0000` characters are removed from `code` and `message` first; then `code` must be non-blank, and `code` is truncated to 64 and `message` to 512 code points. If `code` is blank after removal, the response is UNKNOWN. A 4xx/5xx without a valid REJECTED body is UNKNOWN.
  - FAILED only when a test with the chosen HTTP client proves the request never left. Proven: connection refused, DNS failure and, since 2026-11-29, connect timeout. The JDK client reports a connect timeout as `HttpConnectTimeoutException` (cause `ConnectException`), and it uses that type only while the TCP connection is not established, also when the response timeout expires first; no request byte can have been written. Once the connection exists, a timeout is a plain `HttpTimeoutException` and stays UNKNOWN. Any doubt is UNKNOWN.
  - Any unexpected `RuntimeException` from the provider adapter after the PENDING insert is UNKNOWN, because the request may already have reached the provider. Only the exception type is logged (D10).
  - Response timeout, dropped connection or unparseable body: UNKNOWN.
- D7 GET pagination: offset pagination. `page` is an integer from 1 to 2147483647, default 1. `limit` is from 1 to 100, default 20. The offset is computed as a 64-bit value. Out-of-range or non-numeric values return 400. Order is `createdAt` desc, then `id` desc. Filters combine with AND. The response contains `items`, `page`, `limit` and `hasNext`, computed by fetching `limit + 1` rows. There is no total count. Amended 2026-11-28, approved 2026-11-28:
  - Each item has the D4 response fields. `page` and `limit` in the response are the values applied, defaults included.
  - `page` and `limit` are ASCII digits only: no sign, whitespace, decimal point, exponent or non-ASCII digits. An empty value is invalid, not the default. Leading zeros are allowed (`007` is 7).
  - `status` and `type` are compared exactly, as in D3 (`executed` and ` CREDIT` are invalid). An empty value is invalid.
  - `accountId` is matched exactly. An empty or blank value, more than 64 code points (A3) or a `\u0000` character is invalid, because no stored row can match it.
  - A parameter given more than once is invalid, because the intended value cannot be known (as the repeated header in D8).
  - An unknown parameter returns 400, so a misspelled filter never returns unfiltered results (as A8 for body fields). Names are compared exactly.
  - A query string that cannot be decoded (an invalid percent-encoding such as `%ZZ` or `%`, percent-encoded bytes that are not UTF-8, or a parameter with an empty name) returns 400 ProblemDetail with `code` `MALFORMED_REQUEST` and no `field`, because no parameter name can be trusted.
  - Errors are 400 ProblemDetail with `code` `INVALID_QUERY_PARAMETER` (invalid value or repeated parameter) or `UNKNOWN_QUERY_PARAMETER`, and a `field` property with the parameter name, truncated to 64 code points (D3). The value is never echoed. When several parameters are invalid, only one is reported, and which one is not part of the contract.
- D8 Optional `Idempotency-Key` header (ADR 0002):
  - The header must appear at most once. A request with more than one `Idempotency-Key` field returns 400, because the intended key cannot be known. A single field is used as received, commas included.
  - The key is 1 to 64 characters, and every character is printable ASCII (0x21 to 0x7E). Any other character (space, tab, control characters, anything outside ASCII), an empty value and more than 64 characters return 400. HTTP header bytes outside ASCII have no single agreed decoding, so they are rejected instead of being interpreted.
  - An invalid key returns 400 ProblemDetail with `code` `INVALID_IDEMPOTENCY_KEY`, without a `field` property and without echoing the value.
  - Validation order: the body checks that return 400 in `api` run first, then the key, then the domain checks (D3 order). The first violation is returned.
  - Keys are compared exactly: case-sensitive, no trimming or normalization beyond what the HTTP server applies to header values.
  - `409` `IDEMPOTENCY_KEY_REUSED` carries no transaction id and no stored values: the key scope is global and there is no authentication, so it must not reveal another request's transaction.
  - A replay returns the same body shape as an original request with the persisted status: the transaction for 201 and 202, and the `PROVIDER_NOT_REACHED` problem with `transactionId` for FAILED. Amended 2026-11-29: a replay of a `FAILED` transaction first re-attempts it (D20).
  - When the atomic insert reports the key as taken, the row that holds it is committed, and the service never deletes rows, so the read that follows always finds it, whatever requests run at the same time. A missing row means the data was changed from outside and is answered as an unexpected error (500).
- D9 A provider POST that may have been sent is never retried. Amended 2026-11-29: a call proven not sent is retried by the adapter within the bounds of D19, and a replay re-attempts a `FAILED` transaction (D20); both act only when no request left. The HTTP client never sends a request twice: tests show exactly one request for a 5xx, a 429, a response timeout and a dropped connection (AC 19). After a refused connection the JDK client tries the TCP connection once more by itself, before any request is written, so one attempt of D19 can be more than one TCP connection attempt. Redirect following is disabled (D6).
- D10 Final save: a conditional update applied only while the row is still PENDING. If it fails, POST returns 202 with status PENDING and the id. If it matches no row, nothing is overwritten: the row is re-read and POST responds according to the persisted status (D2), and the anomaly is logged. If the re-read fails or the row is still PENDING, POST returns 202 PENDING. Log lines record the internal id, the classified outcome and the provider transaction id if any. They never contain `accountId`, request or response bodies, or other sensitive data. Logs do not replace persistence. An unexpected error (AC 44) is logged without any exception message or value: database and driver messages can echo row values such as `accountId`. Losing the messages is a deliberate trade-off against easier debugging; the stack frames are logged since 2026-11-29 (D18). Amended 2026-11-29: every provider call classified UNKNOWN writes exactly one WARN line with the internal id and the cause type. The cause type is `http-` followed by the status code when the provider answered with a response that D6 does not accept, or the class name of the exception for an I/O failure or an unexpected exception of the adapter. It contains nothing from the response body and no exception message.
- D11 Indexes: `(account_id, created_at DESC, id DESC)` and `(created_at DESC, id DESC)`. No index on `status` or `type` without EXPLAIN ANALYZE evidence. Amended 2026-11-29: migration V3 adds the reconciliation index `transactions_reconciliation_idx` on `(created_at DESC, id DESC) WHERE status IN ('UNKNOWN', 'PENDING')`, with EXPLAIN evidence for `?status=UNKNOWN` in `docs/evidence/`. It is partial, so it stays small: only rows waiting for reconciliation are in it. V3 uses a plain `CREATE INDEX`, which blocks writes to the table while it builds; on a large live table the index has to be built `CONCURRENTLY` out of band first (known limit).
- D12 `GET /transactions/{id}` (2026-11-29):
  - Returns 200 with the D4 fields, the same body `POST` returns, for a transaction in any status. A `FAILED` transaction is also 200 here: only `POST` maps `FAILED` to 503 (D2).
  - `id` must be the canonical text form of a UUID: 36 characters, `8-4-4-4-12` hexadecimal digits, in either case. Anything else returns 400 ProblemDetail with `code` `INVALID_TRANSACTION_ID`, without a `field` property, without echoing the value and without a database query.
  - A well-formed `id` with no stored transaction returns 404 ProblemDetail (`application/problem+json`) with `code` `TRANSACTION_NOT_FOUND`. The `id` is not echoed.
  - Query parameters are ignored on this resource.
  - Database unavailable and unexpected errors answer as in D2 (503 `SERVICE_UNAVAILABLE`, 500 `INTERNAL_ERROR`).
  - `POST` responses 201 and 202, replays included (D8), carry `Location: /transactions/{id}`. It is a relative reference (RFC 9110, 10.2.2) made of the path only, so it does not depend on the `Host` header or on forwarded headers. The 503 `PROVIDER_NOT_REACHED` problem has no `Location`; its `transactionId` property identifies the row.
  - No response carries `Retry-After`: the service cannot know when an `UNKNOWN` or `PENDING` transaction will be reconciled, or when the provider will be reachable again.
- D13 Domain invariants (2026-11-29): the `accountId` rules (non-blank, at most 64 Unicode code points, no `\u0000`) are enforced by a domain value type that `Transaction.pending` and the use case require, so a new `PENDING` transaction cannot be created through them with an invalid `accountId`. Rows read back from the database are not validated again. `api` keeps only the JSON shape checks (presence, JSON types, unknown fields, exact enum names) and the `description` rules (A3), which were not part of this change. Responses, codes and the validation order (D8) do not change: `api` builds the domain value at the point where it used to check, and maps its violations to `MISSING_FIELD` (blank), `FIELD_TOO_LONG` and `INVALID_FIELD_VALUE` (`\u0000`) with `field` `accountId` for `POST`, and to `INVALID_QUERY_PARAMETER` for the `accountId` filter (D7).
- D14 Provider protection (2026-11-29), inside the provider adapter only; the use case and the `TransactionProvider` port do not change. All defaults are ASSUMPTIONS, not measured.
  - Concurrency limit: at most `transactions.provider.max-concurrent-calls` (default `50`, at least 1) provider calls are in flight. One more call is rejected at once: no queue and no wait.
  - Circuit breaker (resilience4j core module, ADR 0003): a count-based window of the last `transactions.provider.circuit-breaker.sliding-window-size` calls (default `20`). Once `minimum-calls` (default `10`) are recorded and the failure rate reaches `failure-rate-threshold` percent (default `50`), the circuit opens for `open-duration` (default `10s`). After that it lets `half-open-calls` (default `3`) through and closes if their failure rate is below the threshold; otherwise it opens again. The library caps `minimum-calls` at the window size instead of rejecting a larger value. There is no background task: the state changes on the first call after the wait. Each state change is logged once.
  - A failure for the breaker is an I/O failure of the call (response timeout, connect timeout, dropped connection, connection refused, DNS failure, or a connection that fails while the response body is read, whatever the status) or a 5xx response without a valid REJECTED body (D6). Not failures: a valid APPROVED; a valid REJECTED with any status, 5xx included, because R9 lets the provider reject with a 5xx and that is a business answer from a working provider; any 4xx, 429 included; a 2xx or 3xx that breaks the contract (the outcome is UNKNOWN, but the provider answered). A call rejected by the limit or by the open circuit is not recorded. An unexpected exception of the adapter is not recorded either.
  - The limit is checked first, then the circuit. A rejected call was provably not sent, so the adapter returns `NotReached` and the existing flow applies: the row becomes `FAILED` and `POST` returns 503 `PROVIDER_NOT_REACHED` with `transactionId` (D2). As for any `FAILED`, a replay with the same `Idempotency-Key` re-attempts it (D20) and gets 503 again while the call is still rejected. A call rejected by the limit or the circuit is not retried (D19). D6 is unchanged for every call that is sent.
  - The application does not start if a property is invalid.
- D15 Database timeouts (2026-11-29). Defaults are ASSUMPTIONS, not measured.
  - Statement timeout: `spring.jdbc.template.query-timeout`, set from `DB_STATEMENT_TIMEOUT` (default `2s`; Spring Boot truncates it to whole seconds, so a value under `1s` disables it). It applies to every statement of the repository and not to Flyway. The driver cancels the statement (SQLState `57014`), which Spring reports as a `QueryTimeoutException`. That is not a `DataAccessResourceFailureException`, so the existing paths apply: 500 `INTERNAL_ERROR` on `GET` and before the PENDING insert (D2), 202 `PENDING` when it hits the final save (D10).
  - Socket timeout: the PostgreSQL driver property `socketTimeout`, set from `DB_SOCKET_TIMEOUT_SECONDS` (default `10`, whole seconds as the driver defines it). It bounds a read on a connection whose server or network stopped answering, where a cancel cannot arrive. It is longer than the statement timeout so that the statement timeout fires first. It applies to every connection of the pool, Flyway's included: a migration statement that runs longer fails start-up, so the variable has to be raised for a deployment with a long migration (known limit).
- D16 Query bounds (2026-11-29, amends D7): `page` × `limit` must not exceed 10,000, so the deepest row an offset query can reach is the 10,000th. A request beyond it returns 400 `INVALID_QUERY_PARAMETER` with `field` `page`. `limit` uses its default when absent. Keyset pagination (a cursor on `created_at`, `id`) is the way to read further and is future work.
- D17 Health (2026-11-29): Spring Boot Actuator with only the `health` endpoint exposed over HTTP. `GET /actuator/health` returns 200 `{"status":"UP"}`, or 503 when the database check fails. Spring Boot's other default checks stay enabled (disk space below its 10 MB default threshold, SSL certificates), so they can also answer 503. Details are never shown, and the liveness and readiness groups that Spring Boot 4 enables by default are turned off so the body is exactly that. The provider is not part of health: with the provider down the instance still serves queries. The endpoint is operational, not part of the API contract in `docs/openapi.yaml`. The compose healthcheck uses it.
- D18 Request id and error logs (2026-11-29):
  - A request header `X-Request-Id` is used when it appears once and is 1 to 64 characters of `A-Z`, `a-z`, `0-9`, `.`, `_` and `-`. Otherwise (absent, repeated, longer, any other character) the service generates a random UUID. A bad value is never an error and is never logged.
  - The id is in the logging context (MDC key `requestId`) for the whole request, is printed in every log line of that request, and is returned as the `X-Request-Id` response header on every response, problems included.
  - The log line of an unexpected error (500) or of an unavailable database (503 `SERVICE_UNAVAILABLE`) records the exception type, the type of the root cause and, when an SQL error is in the cause chain, its SQLState (`-` when there is none). It contains no exception message and no values (D10).
  - Amended 2026-11-29: the log event of an unexpected error (500) also lists the stack frames of the root cause, one per line as `at class.method:line`, at most 50. A frame is a code location, not data. The message of every exception in the chain is still left out. The 503 `SERVICE_UNAVAILABLE` line has no frames: the cause is known and the line repeats for every request while the database is down.
- D19 Retry of a call proven not sent (2026-11-29), inside the provider adapter only; the use case and the `TransactionProvider` port do not change. The numbers are ASSUMPTIONS, not measured, and are fixed in the adapter, not configuration.
  - When an attempt ends in a failure that D6 proves not sent (connection refused, DNS failure, connect timeout), the adapter tries again: at most 2 retries, so at most 3 attempts for one call. Every other result ends the call at once and is classified by D6: any response, a response timeout, a dropped connection, or any failure after a request byte may have been written is never retried.
  - Backoff with jitter: the wait before the first retry is at most 100 ms and before the second at most 200 ms; the actual wait is random between half of that value and the value.
  - Time bound: a retry starts only if the time since the first attempt began, plus the full backoff, plus one connect timeout is at most half of the response timeout. So an attempt that fails again before connecting ends within half of the response timeout, counted from the start of the call. An attempt that does connect is a normal sent request and has the full response timeout from then on. With the defaults (connect 2 s, response 5 s) a refused connection or a DNS failure, which fail in milliseconds, get their 3 attempts in about 0.3 s, and a connect timeout is not retried, because a second attempt could end 4.1 s after the start. A connect timeout is retried only with a shorter `connect-timeout` (for example 500 ms).
  - Circuit and limit (D14): the call keeps the one concurrency slot it acquired for all its attempts and waits, so retries never add calls in flight; a call rejected by the limit is not retried. Every attempt needs its own permission from the circuit, asked before the wait: if the circuit refuses, the call ends as `NotReached` without waiting and without another attempt. Every failed attempt is recorded by the breaker as one failure.
  - If the thread is interrupted during a wait, the call ends as `NotReached` and the interrupt flag stays set.
  - When every attempt was not sent, the result is `NotReached`: the row becomes `FAILED` and `POST` returns 503 (D2). There is still one row per transaction, and the number of attempts is not stored.
- D20 Re-attempt of a `FAILED` transaction on replay (2026-11-29, amends D8 and ADR 0002):
  - A request whose `Idempotency-Key` and content match a stored `FAILED` transaction re-attempts that transaction: same `id`, same `createdAt`, same row. `FAILED` is stored only when the request was proven not sent (D6, D14), so a new attempt cannot execute it twice.
  - The repository puts the row back to `PENDING` with one conditional update that applies only while the status is `FAILED` and reports whether it changed the row. Only the request whose update changed the row calls the provider (D19 applies) and stores the result with the final save of D10. Its response follows the new status (D2).
  - A request whose update changed nothing (another request was first) reads the row again and answers from the status it finds (D2): 202 while the other request's call is in flight, otherwise its result. It never calls the provider. If it finds `FAILED` again, it answers 503 without another attempt, so one request makes at most one re-attempt.
  - The same key with different content is still 409, and is checked first. A `FAILED` transaction stored without a key is never re-attempted, and `GET` never re-attempts.
  - If the process stops between the update and the final save, the row stays `PENDING` (section 7). The same happens if the update is applied but its answer is lost (the connection drops after the commit): the request fails without a provider call and the row stays `PENDING`, although nothing was sent. Later replays answer 202, and the row needs reconciliation like any stale `PENDING` row (known limit).
- D21 Details of 400 problems (2026-11-29, amends D3): `detail` is a fixed sentence chosen by `code` and `field`. It states the rule and never contains the received value, a parser message or a name sent by the client. Clients decide on `code` and `field`; the wording of `detail` is not a stable contract. A combination that is not in the table has the detail `The request is not valid.`

  | `code` | `field` | `detail` |
  |---|---|---|
  | `MALFORMED_REQUEST` (request body) | none | The request body must be one JSON object without duplicate keys. |
  | `MALFORMED_REQUEST` (query string, D7) | none | The query string must be valid percent-encoded UTF-8 and every parameter needs a name. |
  | `UNKNOWN_FIELD` | any | The field is not allowed. Allowed fields: accountId, type, amount, currency, description. |
  | `MISSING_FIELD` | `accountId` | accountId is required and must not be blank. |
  | `MISSING_FIELD` | `type` | type is required. |
  | `MISSING_FIELD` | `amount` | amount is required. |
  | `MISSING_FIELD` | `currency` | currency is required and must not be blank. |
  | `INVALID_FIELD_VALUE` | `accountId` | accountId must be a string without the NUL character. |
  | `INVALID_FIELD_VALUE` | `type` | type must be CREDIT or DEBIT. |
  | `INVALID_FIELD_VALUE` | `amount` | amount must be a JSON number. |
  | `INVALID_FIELD_VALUE` | `currency` | currency must be a string without the NUL character. |
  | `INVALID_FIELD_VALUE` | `description` | description must be a string without the NUL character, or null. |
  | `FIELD_TOO_LONG` | `accountId` | accountId must have at most 64 characters. |
  | `FIELD_TOO_LONG` | `description` | description must have at most 255 characters. |
  | `INVALID_IDEMPOTENCY_KEY` | none | Idempotency-Key must be sent once and have 1 to 64 printable ASCII characters without spaces. |
  | `INVALID_TRANSACTION_ID` | none | The transaction id must be a UUID written as 8-4-4-4-12 hexadecimal digits. |
  | `INVALID_QUERY_PARAMETER` | `accountId` | accountId must be given once, not blank, with at most 64 characters and without the NUL character. |
  | `INVALID_QUERY_PARAMETER` | `status` | status must be given once and be one of PENDING, EXECUTED, REJECTED, UNKNOWN, FAILED. |
  | `INVALID_QUERY_PARAMETER` | `type` | type must be given once and be CREDIT or DEBIT. |
  | `INVALID_QUERY_PARAMETER` | `page` | page must be given once and be a whole number from 1 to 2147483647, and page times limit must not exceed 10000. |
  | `INVALID_QUERY_PARAMETER` | `limit` | limit must be given once and be a whole number from 1 to 100. |
  | `UNKNOWN_QUERY_PARAMETER` | any | The query parameter is not allowed. Allowed parameters: accountId, status, type, page, limit. |

  The details of `INVALID_AMOUNT_SCALE` and `AMOUNT_OUT_OF_RANGE` (400) and of the 422 codes were already specific and do not change.
- D22 CORS (2026-11-29): off by default. `transactions.cors.allowed-origins` (set from `CORS_ALLOWED_ORIGINS`, empty by default) lists exact origins; while it is empty no CORS response header is sent. When it is set, `/transactions` and `/transactions/{id}` accept `GET` and `POST` from those origins, allow the request headers `Content-Type` and `Idempotency-Key`, expose `Location` and `X-Request-Id`, and do not allow credentials. Compose sets it to the Swagger UI origin only (`http://localhost:8081` by default), so "Try it out" can call the API from the browser.

## 5. Acceptance criteria
1. A valid CREDIT of 1500.00 MXN with a provider 200 valid APPROVED returns 201 and status EXECUTED. `providerTransactionId`, `balanceAfter` and `executedAt` come from the provider, the rejection fields are null, and the row is persisted.
2. A valid DEBIT with a provider 4xx/5xx valid REJECTED body returns 201 and status REJECTED. `balanceAfter`, `providerTransactionId` and `executedAt` are null, and `rejectionCode` and `rejectionMessage` are persisted and returned.
3. `amount` = 1.00, 0.99, 0 or negative returns 422 `AMOUNT_TOO_LOW`, and the provider is not called.
4. `amount` = 1.01 is accepted.
5. A DEBIT of 10000.00 is accepted. A DEBIT of 10000.01 returns 422 `DEBIT_LIMIT_EXCEEDED`, and the provider is not called.
6. A CREDIT of 10000.01 or 1000000.00 is accepted.
7. `currency` = `USD` or `mxn` returns 422 `UNSUPPORTED_CURRENCY`, and the provider is not called.
8. The following return 400, and the provider is not called: a missing or invalid `type` (including `credit`), a missing or blank `accountId` or `currency`, a missing or non-numeric `amount`, malformed JSON, or an unknown request field.
9. `amount` = 10.001 returns 400 `INVALID_AMOUNT_SCALE`, and the provider is not called. 10.000 and 10.00 are accepted and stored as 10.00.
10. A CREDIT of 100000000000000000.00 returns 400 `AMOUNT_OUT_OF_RANGE`. 99999999999999999.99 is accepted.
11. An `accountId` of 65 characters returns 400, and 64 is accepted. A `description` of 256 characters returns 400, and 255 is accepted. An absent or null `description` is stored and returned as null.
12. The PENDING row is committed before the provider call, and no database transaction is open during the call.
13. A response slower than the configured response timeout, a dropped connection, or an unparseable body gives UNKNOWN and 202.
14. A 200 breaking any APPROVED invariant in D6 (status, `transactionId` missing/blank/129 characters, `balance` missing/3 decimals/out of range, `executedAt` missing/invalid) gives UNKNOWN and 202. So does a 201 with an APPROVED body, and a `transactionId` containing `\u0000`.
15. A 4xx, 5xx or 429 whose body is empty, non-JSON, has a status other than REJECTED, or has a blank `code` gives UNKNOWN and 202.
16. A REJECTED body without `message` gives REJECTED with `rejectionMessage` null. A 100-code-point `code` is stored as its first 64 code points, and a 1000-code-point `message` as its first 512; a `code` made of supplementary characters (e.g. emoji) is cut at 64 code points without splitting a surrogate pair. `\u0000` is removed from `code` and `message` before validation and truncation; a `code` consisting only of `\u0000` gives UNKNOWN.
17. Unknown extra fields in a provider response do not change its classification.
18. For each candidate in D6 (connection refused, DNS failure, connect timeout), a test with the chosen client shows whether the request reached the server. Only proven cases give FAILED and 503 `PROVIDER_NOT_REACHED` with `transactionId`. The rest give UNKNOWN. Amended 2026-11-29: a connect timeout is proven not sent (AC 66).
19. The provider mock records exactly one request for a 5xx, a 429, a response timeout and a dropped connection.
20. With `Idempotency-Key` K, the first POST creates one row and calls the provider once. A repeat with the same K and content returns the same `id` with the D2 status code, and the provider is not called again.
21. With the same K, `amount` 1500 then 1500.00, or `description` absent then null, counts as the same content. `description` `""` then null, with the same K, returns 409.
22. The same K with different content returns 409 `IDEMPOTENCY_KEY_REUSED`, and the provider is not called.
23. Against a real PostgreSQL instance, ten POSTs with the same K and content are released together by a barrier. The test asserts exactly one row and exactly one provider call, and every response carries the same `id`. A barrier makes the collision likely but does not guarantee every interleaving is exercised.
24. A repeat while the original is PENDING returns 202 with the PENDING transaction. A repeat of a FAILED original re-attempts it (amended 2026-11-29, D20, AC 69).
25. An `Idempotency-Key` that is empty, whitespace only, 65 characters long, or contains a character outside printable ASCII 0x21 to 0x7E (e.g. an inner space or `é`) returns 400, with no row and no provider call. A 64-character key is accepted, and so are keys using `!` and `~`.
26. An invalid request carrying K returns 400 or 422 and stores nothing. A later valid request with K executes normally.
27. When the final save is made to fail, POST returns 202 with status PENDING and the `id`, and the row stays PENDING. One log line contains the internal id, the outcome and the provider transaction id if any, and no bodies and no `accountId`.
28. The final update does not modify a row that is no longer PENDING. In that case POST responds according to the persisted status and logs the anomaly. If the re-read fails, or the row is PENDING, POST returns 202 PENDING.
29. A provider `executedAt` with nanoseconds is stored and returned truncated to microseconds. `createdAt` has at most microsecond precision.
30. `GET /transactions` without parameters returns at most 20 items ordered by `createdAt` desc, `id` desc.
31. `accountId`, `status` and `type` filters return only rows matching all given filters.
32. The following return 400: an invalid `status` or `type`; `page` = 0, -1, `abc` or 2147483648; `limit` = 0 or 101.
33. With 21 matching rows and `limit` = 20, page 1 has 20 items and `hasNext` true, and page 2 has 1 item and `hasNext` false. A page beyond the last returns 200, empty `items` and `hasNext` false. The response has no total count.
34. Reproducible EXPLAIN ANALYZE evidence on 1,000,000 synthetic rows, with the data distribution and the generation script documented, shows that the `accountId`-filtered query and the unfiltered query use the D11 indexes. This is documented evidence, not an automated test on the plan. There are no indexes on `status` or `type`.
35. Monetary values are serialized with scale 2 and never pass through floating point.
36. A request with `amount` 10.000 reaches the provider mock as `10.00` (A5).
37. With the database unavailable, POST returns 503 `SERVICE_UNAVAILABLE` without an id, and the provider is not called.
38. Replaced by AC 61 on 2026-11-29 (D16). The offset is still computed as a 64-bit value in the use case and the repository.
39. A `\u0000` in `accountId`, `currency`, `type` or `description` returns 400, and the provider is not called.
40. A provider 3xx (302, 307) gives UNKNOWN and 202; the redirect target receives no request.
41. An `amount` that cannot be parsed as a decimal number, such as `1E+2147483648` (exponent beyond the `int` range), returns 400, and the provider is not called.
42. An `amount` sent as a JSON string, such as `"1500.00"`, returns 400, and the provider is not called. No string-to-number coercion is applied.
43. An `amount` sent as the JSON number `1e3` or `1500.0` is accepted and stored as 1000.00 and 1500.00.
44. Only a `DataAccessResourceFailureException` returns 503 `SERVICE_UNAVAILABLE`. Any other unexpected error returns 500 ProblemDetail with `code` `INTERNAL_ERROR`, and the body contains no stack trace, exception class or exception message.
45. `GET /transactions` with an `accountId` that is empty, blank, 65 code points long or contains `\u0000` returns 400 `INVALID_QUERY_PARAMETER` with `field` `accountId`. A 64-code-point `accountId` returns 200.
46. `page` or `limit` that is empty, `+1`, ` 1`, `1.0`, `1e1` or written with non-ASCII digits returns 400 `INVALID_QUERY_PARAMETER`. `page` = `01` returns 200 as page 1.
47. Any of `accountId`, `status`, `type`, `page` or `limit` given twice returns 400 `INVALID_QUERY_PARAMETER`, even with equal values.
48. An unknown query parameter (e.g. `accountid` or `foo`) returns 400 `UNKNOWN_QUERY_PARAMETER` with its name in `field`, truncated to 64 code points.
49. `GET /transactions?accountId=%ZZ`, `?accountId=%`, `?accountId=%C3` and `?=x` return 400 `MALFORMED_REQUEST` without `field`, not 500.
50. `GET /transactions/{id}` of a stored transaction returns 200 with the body `POST` returned for it. For a `FAILED` transaction it returns 200 with status `FAILED`. An `id` written in upper case finds the same row.
51. A well-formed `id` that is not stored returns 404 `application/problem+json` with `code` `TRANSACTION_NOT_FOUND`, and the body does not contain the `id`.
52. An `id` that is not a canonical UUID (`abc`, 35 or 37 characters, a non-hexadecimal digit, `1-1-1-1-1`) returns 400 `INVALID_TRANSACTION_ID` without `field` and without the value.
53. A `POST` answered 201 or 202, a replay included, carries `Location: /transactions/{id}`, and a `GET` of that path returns the transaction. The 503 `PROVIDER_NOT_REACHED` response has no `Location`. Neither a 202 nor a 503 carries `Retry-After`.
54. The domain rejects an `accountId` that is blank, longer than 64 code points or contains `\u0000`, and accepts 64 code points. The HTTP responses of AC 8, 11, 39 and 45 are unchanged.
55. With `max-concurrent-calls` calls in flight, one more call returns `NotReached` at once and the provider mock records no request for it. When a call ends, the next one is sent.
56. With the concurrency limit reached by slow provider calls, `GET /transactions` answers 200 while those calls are still in flight, and the `POST` over the limit returns 503 `PROVIDER_NOT_REACHED` with a `FAILED` row.
57. After enough failed calls (D14) the circuit opens: the next call returns `NotReached` and the provider mock records no request for it. After `open-duration` a call is sent again, and successful calls close the circuit.
58. Valid REJECTED responses with a 4xx and with a 5xx status, and 4xx responses without a valid body, do not open the circuit, however many there are.
59. While a statement cannot finish within the statement timeout (the table is locked by another session), `GET /transactions` returns 500 `INTERNAL_ERROR` after about that timeout instead of waiting for the lock.
60. Connections of the pool carry the configured socket timeout.
61. `page` × `limit` above 10,000 returns 400 `INVALID_QUERY_PARAMETER` with `field` `page`: `page=101&limit=100`, `page=501` (default limit 20) and `page=2147483647&limit=100`. `page=100&limit=100` and `page=500` return 200.
62. Migration V3 creates `transactions_reconciliation_idx` as in D11, and `docs/evidence/` shows an EXPLAIN plan that uses it for the `status = 'UNKNOWN'` query.
63. `GET /actuator/health` returns 200 with status `UP` and no details. With the database unavailable it returns 503. No other Actuator endpoint answers (`/actuator/env` and `/actuator/metrics` are 404).
64. A valid `X-Request-Id` is returned unchanged on a success response and on a problem response. Without the header, or with an unsafe value (65 characters, a space, a non-ASCII character), the response carries a generated UUID instead. A log line written during the request contains the id.
65. The log line of an unexpected error contains the exception type, the root cause type and, for an SQL error, the SQLState, and does not contain the exception message.
66. A connect timeout gives `NotReached`. A unit test classifies the exception chain the JDK client produces (`HttpConnectTimeoutException` caused by `ConnectException`), and a test with the real client against a listening socket that never completes the connection (its accept queue is full) gets `NotReached`. A timeout after the connection exists (AC 13) is still UNKNOWN.
67. With a provider that refuses the connection twice and then answers a valid APPROVED, one call returns `Approved` after two waits (the first between 50 and 100 ms, the second between 100 and 200 ms), and the provider records exactly one request. With a provider that always refuses, one call returns `NotReached` after exactly 3 attempts.
68. No retry happens when the time bound of D19 does not allow it (a connect timeout equal to the response timeout: one attempt), or when the circuit opens after a failed attempt (no further attempt and no wait). AC 19 still holds: one request for a 5xx, a 429, a response timeout and a dropped connection.
69. A repeat with the same key and content of a `FAILED` transaction calls the provider once and stores and returns the new outcome under the same `id` (for example 201 `EXECUTED`). When the conditional update changes nothing, the request does not call the provider and answers from the row as it is then. The update changes a row only while it is `FAILED`.
70. Against a real PostgreSQL instance, ten repeats of a `FAILED` transaction with the same key and content are released together by a barrier. The provider records exactly one request, there is one row, every response carries the same `id` with status 201 or 202, and the row ends `EXECUTED`. As in AC 23, a barrier makes the collision likely but does not guarantee every interleaving.
71. A provider call classified UNKNOWN writes exactly one WARN line with the transaction id and the cause type (`http-502` for a 502 without a valid body; the exception class name for an I/O failure and for an unexpected exception of the adapter). The line contains no `accountId`, amount or description.
72. The log event of an unexpected error lists the root cause's stack frames as `at class.method:line`, at most 50, and contains no exception message of the chain: an error whose messages carry an `accountId`, an amount and a description leaves none of them in the log.
73. Every 400 response carries the `detail` of the D21 table for its `code` and `field`, and no `detail` contains the value that was sent.
74. With `transactions.cors.allowed-origins` set to one origin, a preflight for `POST /transactions` from it with `Content-Type` and `Idempotency-Key` is allowed for that origin without credentials, and an actual request from it exposes `Location` and `X-Request-Id`. Without the property, neither carries `Access-Control-Allow-Origin`.

## 6. Edge cases
- `amount` sent as a string (AC 42), as `1e3`, or as `1500.0` (AC 43).
- Empty-string `description` is stored as `""` (A3).
- Many rows with an identical `createdAt` keep a stable order through `id`.
- Concurrent POSTs with the same `Idempotency-Key` (AC 23).
- A provider `balance` that is negative is accepted if it fits in `NUMERIC(19,2)`.

## 7. Failure cases
- Database unavailable before the PENDING insert: 503 `SERVICE_UNAVAILABLE`, and the provider is not called.
- Process crash between the provider call and the final save: the row stays PENDING and needs manual reconciliation.
- All provider outcomes: D6, AC 13 to 19.
- Provider slow or failing: the concurrency limit and the circuit breaker reject calls without sending them (D14, AC 55 to 58).
- Provider not reached: bounded retry inside the call (D19, AC 67, 68), then `FAILED`; a replay with the same key re-attempts it (D20, AC 69, 70).
- Database slow or not answering: statement and socket timeouts (D15, AC 59, 60).
- Final save failure: D10, AC 27.

## 8. Resolved questions
Q1 (lowercase currency): D3. Q2 (final save fails): D10. Q3 (PENDING replay): ADR 0002. Q4 (key scope and expiry): ADR 0002. Q5 (WireMock): accepted for provider tests and, in a later phase, as a container-based local mock with JSON mappings; version in ADR 0003. Q6 (exact versions): ADR 0003. Q7 (connect timeout): D6. Q8 (FAILED and the same key): ADR 0002. Q9 (validation order): D3. Q10 (lowercase type): D3. Q11 (empty description): A3. Q12 (final update matches no row): D10. Q13 (dataset size): AC 34.

## 9. Open questions
None.

## 10. Amendments
2026-11-28: D2, D3, D6, D10, A6 and acceptance criteria 42 to 44 were amended during `feat/execute-transaction` and approved by the owner.
2026-11-28: D8 (key occurrence, length, error code, validation order, exact comparison, 409 and replay bodies) and A9 (hash encoding and storage) were added during `feat/idempotency`, approved 2026-11-28.
2026-11-28: D8 and acceptance criterion 25 restrict `Idempotency-Key` to printable ASCII 0x21 to 0x7E, at the owner's request; ADR 0002 updated to match.
2026-11-28: D7 query parameter rules (item shape, digit-only `page` and `limit`, exact filters, `accountId` limits, repeated and unknown parameters, error codes, undecodable query strings) and acceptance criteria 45 to 49 were added during `feat/transaction-query`, approved 2026-11-28.
2026-11-29: D11 (reconciliation index), D12 to D18, the changes to R15, the non-goals and A3, and acceptance criteria 50 to 65 (AC 38 replaced by 61) were added during `feat/review-hardening` in answer to a senior review. The owner requested each item on 2026-11-29; the details the request did not state (error codes, id and header formats, what counts as a breaker failure, default values, the field reported by D16) are listed in the pull request for the owner's review.
2026-11-29: D19 (bounded retry of calls proven not sent), D20 (a replay re-attempts a `FAILED` transaction), D21 (fixed 400 details), the changes to R15, the non-goals, D6 (connect timeout is `FAILED`), D8, D9, D10 and D18 (UNKNOWN WARN line, stack frames without messages), D14, AC 18 and 24, and acceptance criteria 66 to 73 were added during `feat/final-review-fixes` at the owner's request after the final review. The details the request did not state (the time bound of D19 and its fixed numbers, the cause types of D10, the frame limit of D18, what a request that loses the D20 update answers, the D21 sentences) are listed in the pull request for the owner's review.
2026-11-29: D22 (CORS, off by default) and acceptance criterion 74 were added during `chore/defaults-and-demo` at the owner's request, for the Swagger UI service in compose.
