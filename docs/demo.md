# Live demo with Swagger UI

A script for showing the API in about ten minutes. Every result below was checked on 2026-11-29 against a fresh `docker compose up -d --build --wait` (no `.env`, default ports), with the same bodies sent by curl with Swagger UI's `Origin` header. Ids, provider ids and timestamps vary between runs.

## Before the demo

- [ ] Start the stack 5 minutes early: `docker compose up -d --build --wait`.
- [ ] Need an empty database (for example, a second run of the demo, because the keys below are already used)? Reset with `docker compose down -v`, then start again.
- [ ] Warm it up with one request: in Swagger UI, `GET /transactions` with `limit` 1 → 200 `{"items":[],...}` on an empty database.
- [ ] Have open: Swagger UI at http://localhost:8081 (use `localhost`: CORS allows only that origin) and a terminal in the repository for the proof commands.

In Swagger UI, open an operation, click **Try it out**, paste the body, set `Idempotency-Key` when the step gives one, and click **Execute**.

## Proof commands

**P1, latest rows:**

```sh
docker compose exec postgres psql -U transactions -d transactions -c "SELECT id, status, provider_transaction_id, idempotency_key FROM transactions ORDER BY created_at DESC LIMIT 5;"
```

**P2, provider calls** (WireMock request journal; it restarts at 0 when the provider container restarts):

```sh
curl -s -X POST localhost:8089/__admin/requests/count -d '{"method": "POST", "url": "/provider/v1/execute"}'
```

## Steps

**1. CREDIT executed:** `POST /transactions`.
`{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN", "description": "Transferencia recibida"}`
Expected: 201, `"status":"EXECUTED"`, a `providerTransactionId` such as `txn-t3vodki0cz6d`, `"balanceAfter":5500.00`.
What this shows: validate, store `PENDING`, call the provider once, store the outcome with the provider's balance.

**2. DEBIT executed:** `POST /transactions`.
`{"accountId": "acc-123456", "type": "DEBIT", "amount": 250.00, "currency": "MXN", "description": "Pago de servicios"}`
Expected: 201, `"status":"EXECUTED"`.
What this shows: the same flow for a DEBIT under the 10,000.00 limit.

**3. DEBIT over 10,000.00:** `POST /transactions`.
`{"accountId": "acc-123456", "type": "DEBIT", "amount": 10000.01, "currency": "MXN"}`
Expected: 422 `{"detail":"A DEBIT amount must not exceed 10000.00.",...,"code":"DEBIT_LIMIT_EXCEEDED"}`.
Then P1 shows only the 2 rows of steps 1 and 2, and P2 shows `"count" : 2`.
What this shows: the rules run before the provider: no row, no provider call.

**4. Rejected by the provider:** `POST /transactions`.
`{"accountId": "acc-rejected", "type": "DEBIT", "amount": 250.00, "currency": "MXN"}`
Expected: 201, `"status":"REJECTED"`, `"rejectionCode":"INSUFFICIENT_FUNDS"`.
What this shows: a provider rejection is a stored outcome, not an API error.

**5. Provider too slow:** `POST /transactions`.
`{"accountId": "acc-slow", "type": "CREDIT", "amount": 100.00, "currency": "MXN"}`
Expected: 202 after about 5 s, `"status":"UNKNOWN"`. Copy the `id`, then `GET /transactions/{id}` with it → 200 with the same `UNKNOWN` transaction.
What this shows: after the 5 s response timeout the outcome is uncertain, so it is `UNKNOWN`, never `FAILED`, and it is not retried.

**6. Idempotent replay:** `POST /transactions` with `Idempotency-Key` `demo-order-1`.
`{"accountId": "acc-123456", "type": "DEBIT", "amount": 75.00, "currency": "MXN"}`
Expected: 201 `EXECUTED`. P2 shows `"count" : 5`. Execute the same request again: 201 with the same `id` and `providerTransactionId`, and P2 still shows `"count" : 5`.
Then change `amount` to `80.00`, same key: 409 `{"detail":"The Idempotency-Key was already used with a different request.",...,"code":"IDEMPOTENCY_KEY_REUSED"}`, and P2 is unchanged.
What this shows: a retried request with a key is answered from the database, without a second provider call.

**7. Query with filters:** `GET /transactions` with `accountId` `acc-123456`, `status` `EXECUTED`, `type` `DEBIT`, `limit` 5.
Expected: 200 with the 75.00 and 250.00 DEBITs, newest first, `"page":1,"limit":5,"hasNext":false`.
What this shows: filters combine with AND, offset pagination without a total count.

**8. Provider down, then a safe re-attempt.** In the terminal: `docker compose stop provider`. Then `POST /transactions` with `Idempotency-Key` `demo-retry-1`:
`{"accountId": "acc-123456", "type": "CREDIT", "amount": 300.00, "currency": "MXN", "description": "Reintento seguro"}`
Expected: 503 after about 2 s (connect timeout) `{"detail":"The provider was not reached; the transaction was not executed.",...,"code":"PROVIDER_NOT_REACHED","transactionId":"…"}`.
Then `docker compose start provider`, wait until `docker compose ps provider` shows `healthy`, and execute the same request again: 201 `EXECUTED` with `id` equal to that `transactionId`. P1 shows that row `EXECUTED` with key `demo-retry-1`.
What this shows: `FAILED` means nothing was sent, so a replay with the same key may re-attempt it under the same id.

## Provider mock accounts

The provider mock ([`wiremock/mappings`](../wiremock/mappings)) chooses its answer by `accountId`:

| `accountId` | Provider answer | API result |
|---|---|---|
| `acc-rejected` | 422 `REJECTED` / `INSUFFICIENT_FUNDS` | 201 `REJECTED` |
| `acc-slow` | 200 `APPROVED` after 7 s (the response timeout is 5 s) | 202 `UNKNOWN` |
| `acc-error` | 500 with a non-JSON body | 202 `UNKNOWN` |
| any other | 200 `APPROVED`, random `txn-…` id, `balance` 5500.00 | 201 `EXECUTED` |

## Without Swagger UI

```sh
curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
  -d '{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN"}'
```
