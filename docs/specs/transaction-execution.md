# Spec: Transaction Execution

Labels: **REQUIREMENT** = stated by the challenge. **ASSUMPTION** = our reading where the challenge is silent. **PROPOSED DECISION** = needs owner approval before implementation.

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
- R15 REQUIREMENT (valued, not mandatory): Timeouts, retries and circuit breaker toward the provider.

## 2. Non-goals
- Balance or account management. The provider owns balances and locks.
- Authentication and authorization (known limitation, documented in README).
- Currency conversion or multiple currencies.
- Automatic reconciliation of UNKNOWN/PENDING transactions (manual or future work).
- Messaging, CQRS, microservices, Kubernetes manifests.

## 3. Assumptions
- A1: `amount` with more than 2 decimal places is rejected, not rounded.
- A2: A technical maximum amount exists from the column precision. PROPOSED DECISION: `NUMERIC(19,2)`, so `amount` above 99999999999999999.99 is rejected with 422.
- A3: `accountId` is a required non-blank string. PROPOSED DECISION: max 64 characters. `description` is optional. PROPOSED DECISION: max 255 characters.
- A4: The provider mock is the only provider. Its URL and timeouts are configuration.
- A5: `amount` is sent to the provider as a JSON number with scale 2.

## 4. Proposed decisions (pending approval)
- D1 Statuses: `PENDING`, `EXECUTED`, `REJECTED`, `UNKNOWN`, `FAILED`. Mapping in ADR 0001.
- D2 POST response codes: `201` for EXECUTED and REJECTED; `202` for UNKNOWN; `503` for FAILED, with the transaction `id` in the body.
- D3 Errors: `400` for malformed JSON, missing fields or wrong types; `422` for business rules R5 to R7 and A1 to A3. Body is RFC 9457 ProblemDetail with a stable `code` (e.g. `AMOUNT_TOO_LOW`, `DEBIT_LIMIT_EXCEEDED`, `UNSUPPORTED_CURRENCY`, `INVALID_AMOUNT_SCALE`, `AMOUNT_TOO_HIGH`).
- D4 `balanceAfter` and `providerTransactionId` are `null` unless the provider approved. For REJECTED, store and return the provider `code` and `message` (`rejectionCode`, `rejectionMessage`).
- D5 `createdAt` is set locally when the PENDING row is saved. `executedAt` comes from the provider and is stored separately (null unless approved).
- D6 Provider classification. A 200 with a valid APPROVED body is EXECUTED. A 4xx/5xx with a valid REJECTED body is REJECTED. A 4xx, 5xx or 429 without a valid REJECTED body is UNKNOWN. A 200 that is not a valid APPROVED body is UNKNOWN.
- D7 GET pagination: `page` starts at 1, default 1. `limit` defaults to 20 with a maximum of 100. Out-of-range values return 400. Order is `createdAt` desc, then `id` desc. Response contains `items`, `page`, `limit`, `totalItems`.
- D8 Optional `Idempotency-Key` header (ADR 0002).
- D9 No automatic retry of the provider POST (ADR 0001).

## 5. Acceptance criteria
1. A valid CREDIT of 1500.00 MXN with provider 200 APPROVED returns 201, status EXECUTED, `providerTransactionId` and `balanceAfter` from the provider, and is persisted.
2. A valid DEBIT with a provider 4xx/5xx REJECTED body returns 201 with status REJECTED and `balanceAfter` null, and persists the provider code and message.
3. `amount` = 1.00, 0.99, 0, or negative returns 422 and the provider is not called.
4. `amount` = 1.01 is accepted.
5. DEBIT `amount` = 10000.00 is accepted. DEBIT 10000.01 returns 422 and the provider is not called.
6. CREDIT `amount` = 10000.01 and 1000000.00 are accepted.
7. `currency` other than MXN (e.g. USD) returns 422 and the provider is not called.
8. Missing or invalid `type`, `accountId`, `amount` or `currency`, or malformed JSON, returns 400 and the provider is not called.
9. An amount with more than 2 decimals returns 422 and the provider is not called (A1).
10. The PENDING row is committed before the provider call, and no database transaction is open during the call.
11. A provider response timeout, a dropped connection or an uninterpretable response results in UNKNOWN and 202.
12. A failure known to occur before the request left (e.g. connection refused) results in FAILED and 503 with the `id`.
13. `GET /transactions` without parameters returns the first page ordered by `createdAt` desc, `id` desc.
14. `GET /transactions` with `accountId`, `status` and `type` returns only matching rows. Filters combine with AND.
15. An invalid `status`, `type`, `page` or `limit` value returns 400.
16. No query path loads all rows in memory. Filters and order use indexes.
17. Monetary values are serialized with scale 2 and never pass through floating point.

## 6. Edge cases
- `amount` sent as a string, as `1e3`, or with a trailing zero (`1500.0`).
- Lowercase `mxn` or `credit` (open question Q1 for currency).
- `description` absent, empty, or over the limit.
- Unknown extra JSON fields. PROPOSED DECISION: ignored.
- A `page` beyond the last page returns an empty `items` list with 200.
- Many rows with an identical `createdAt` keep a stable order through `id`.
- Concurrent POSTs with the same `Idempotency-Key` (ADR 0002).

## 7. Failure cases
- Provider 200 with a missing `transactionId`, `balance` or `status != APPROVED`: UNKNOWN (D6).
- Provider 4xx/5xx/429 with an empty, HTML or non-REJECTED body: UNKNOWN (D6).
- Provider slow beyond the response timeout: UNKNOWN.
- Provider unreachable (connection refused, DNS failure): FAILED.
- Database unavailable before the PENDING save: 503, and the provider is not called.
- Final save fails after the provider answered: the row stays PENDING with an uncertain outcome that needs reconciliation (ADR 0001). POST response: open question Q2.
- The process crashes between the provider call and the final save: the row stays PENDING.

## 8. Open questions
- Q1: Is lowercase `mxn` accepted and normalized, or rejected?
- Q2: What does POST return when the final save fails after the provider call?
- Q3: What does a repeated `Idempotency-Key` return while the original is still PENDING?
- Q4: Idempotency key scope (global or per `accountId`) and expiry.
- Q5: Is a mocked provider via WireMock acceptable as both test double and local runtime mock? Needs a dependency approval.
- Q6: Exact versions of Spring Boot, PostgreSQL and the migration tool.
