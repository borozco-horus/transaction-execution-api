# Live demo with Swagger UI

Eight steps, about ten minutes. Every result below was checked on 2026-11-29 on a fresh stack. Ids and timestamps change on every run.

## Before you start

1. Start the stack 5 minutes early:
   ```sh
   docker compose up -d --build --wait
   ```
2. Not the first run? Start from an empty database, because the keys used below can only be used once:
   ```sh
   docker compose down -v
   docker compose up -d --build --wait
   ```
3. Open http://localhost:8081 (type `localhost`, not `127.0.0.1`) and a terminal in the repository.
4. Warm up: open **GET /transactions**, click **Try it out**, then **Execute**. You should see code 200.

## How to run a step

Open the operation, click **Try it out**, replace the whole body with the one in the step, click **Execute**, and read **Server response**.

- Fields come filled in (`limit` is 20). Replace the value; do not type after it.
- Swagger UI shows amounts as `1500` and `5500`. The API really sends `1500.00` and `5500.00`.

## Two checks from the terminal

**Stored rows** shows what is in the database:

```sh
docker compose exec postgres psql -U transactions -d transactions -c "SELECT id, status, provider_transaction_id, idempotency_key FROM transactions ORDER BY created_at DESC LIMIT 5;"
```

**Provider calls** counts the requests the provider received:

```sh
curl -s -X POST localhost:8089/__admin/requests/count -d '{"method": "POST", "url": "/provider/v1/execute"}'
```

## Steps

All bodies go in **POST /transactions** unless the step says otherwise.

### 1. A credit is executed

```json
{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN", "description": "Transferencia recibida"}
```

You should see code 201 with status `EXECUTED`, a `providerTransactionId` and `balanceAfter` 5500.
**Why it matters:** the transaction is saved, sent to the provider once, and saved again with the provider's answer.

### 2. A debit is executed

```json
{"accountId": "acc-123456", "type": "DEBIT", "amount": 250.00, "currency": "MXN", "description": "Pago de servicios"}
```

You should see code 201 with status `EXECUTED`.

### 3. A debit over the 10,000.00 limit is refused

```json
{"accountId": "acc-123456", "type": "DEBIT", "amount": 10000.01, "currency": "MXN"}
```

You should see code 422: "A DEBIT amount must not exceed 10000.00."
Now run both terminal checks: **Stored rows** shows only the 2 rows from steps 1 and 2, and **Provider calls** shows `"count" : 2`.
**Why it matters:** the rules run first. A refused request is not saved and never reaches the provider.

### 4. The provider rejects a transaction

```json
{"accountId": "acc-rejected", "type": "DEBIT", "amount": 250.00, "currency": "MXN"}
```

You should see code 201 with status `REJECTED` and rejection code `INSUFFICIENT_FUNDS`.
**Why it matters:** a rejection by the provider is a saved result, not an error of the API.

### 5. The provider is too slow

```json
{"accountId": "acc-slow", "type": "CREDIT", "amount": 100.00, "currency": "MXN"}
```

The page waits about 5 seconds, then shows code 202 with status `UNKNOWN`. Copy the `id`, open **GET /transactions/{id}**, paste it and execute: code 200 with the same transaction.
**Why it matters:** after the timeout nobody knows if the provider executed it, so it is `UNKNOWN`, not failed, and it is never sent twice.

### 6. The same request sent twice runs once

Type `demo-order-1` in the **Idempotency-Key** field, then use this body:

```json
{"accountId": "acc-123456", "type": "DEBIT", "amount": 75.00, "currency": "MXN"}
```

You should see code 201 with status `EXECUTED`. **Provider calls** shows `"count" : 5`.
Click **Execute** again: the same `id` comes back (only the `x-request-id` header changes) and the count is still 5.
Change the amount to `80.00` and execute: code 409, "The Idempotency-Key was already used with a different request."
**Why it matters:** a client can retry safely. The answer comes from the database, without a second provider call.

### 7. Search with filters

Open **GET /transactions** and set `accountId` to `acc-123456`, `status` to `EXECUTED`, `type` to `DEBIT` and `limit` to `5`.
You should see code 200 with two debits, 75 first and then 250 (newest first).

### 8. The provider is down, then the request is retried safely

Stop the provider:

```sh
docker compose stop provider
```

Type `demo-retry-1` in **Idempotency-Key** and use this body:

```json
{"accountId": "acc-123456", "type": "CREDIT", "amount": 300.00, "currency": "MXN", "description": "Reintento seguro"}
```

After about 2 seconds you should see code 503, "The provider was not reached; the transaction was not executed.", with a `transactionId`.
Start the provider again (the command returns when it is ready):

```sh
docker compose up -d --wait provider
```

Click **Execute** again: code 201 with status `EXECUTED`, and its `id` is that same `transactionId`. **Stored rows** shows it with the key `demo-retry-1`. **Provider calls** shows `"count" : 1`, because the count starts again when the provider restarts.
**Why it matters:** nothing was sent the first time, so sending the same request again cannot execute it twice.

## Test accounts

The simulated provider answers by `accountId`:

| `accountId` | What the provider does | Result |
|---|---|---|
| `acc-rejected` | Rejects it (insufficient funds) | 201 `REJECTED` |
| `acc-slow` | Answers after 7 seconds (the limit is 5) | 202 `UNKNOWN` |
| `acc-error` | Fails with an error 500 | 202 `UNKNOWN` |
| any other | Approves it, balance 5500.00 | 201 `EXECUTED` |

## Without Swagger UI

```sh
curl -s -X POST localhost:8080/transactions -H 'Content-Type: application/json' -d '{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN"}'
```
