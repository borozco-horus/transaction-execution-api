# Demo: start-up check with real outputs

Start the stack as described in the [README quickstart](../README.md#quickstart). Commands use the default ports (app 8080, provider 8089).

## Provider mock outcomes

The provider mock chooses its outcome by `accountId`:

| `accountId` | Provider answer | API result |
|---|---|---|
| `acc-rejected` | 422 `REJECTED` / `INSUFFICIENT_FUNDS` | 201 `REJECTED` |
| `acc-slow` | 200 `APPROVED` after 7 s (the response timeout is 5 s) | 202 `UNKNOWN` |
| `acc-error` | 500 with a non-JSON body | 202 `UNKNOWN` |
| any other | 200 `APPROVED`, random `txn-…` id, `balance` 5500.00 | 201 `EXECUTED` |

`ProviderMockMappingsIT` runs the app against these same mapping files ([`wiremock/mappings`](../wiremock/mappings)).

## Start-up check

Recorded on 2026-11-28 against `docker compose up -d --build --wait` (commands below use the default port 8080; this run mapped the app to 18080 and the provider to 18089 because 8080 was in use on the machine). Ids and timestamps vary between runs.

```console
$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN", "description": "Transferencia recibida"}'
{"id":"fa79c1f1-3644-4a42-8031-e5a2ac074c0d","accountId":"acc-123456","type":"CREDIT","amount":1500.00,"currency":"MXN","description":"Transferencia recibida","status":"EXECUTED","providerTransactionId":"txn-puweglz5ftpp","balanceAfter":5500.00,"createdAt":"2026-11-28T23:17:12.340572Z","executedAt":"2026-11-28T23:17:12Z","rejectionCode":null,"rejectionMessage":null}
201

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-rejected", "type": "DEBIT", "amount": 250.00, "currency": "MXN"}'
{"id":"46d33c18-dde4-4f5a-b7b8-0604a260c4ca","accountId":"acc-rejected","type":"DEBIT","amount":250.00,"currency":"MXN","description":null,"status":"REJECTED","providerTransactionId":null,"balanceAfter":null,"createdAt":"2026-11-28T23:17:12.431502Z","executedAt":null,"rejectionCode":"INSUFFICIENT_FUNDS","rejectionMessage":"The account does not have enough balance to complete the transaction"}
201

$ curl -s -w '\n%{http_code} in %{time_total}s\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-slow", "type": "CREDIT", "amount": 100.00, "currency": "MXN"}'
{"id":"f53dd26c-ffbb-4d74-9de0-20a1e27eab42","accountId":"acc-slow","type":"CREDIT","amount":100.00,"currency":"MXN","description":null,"status":"UNKNOWN","providerTransactionId":null,"balanceAfter":null,"createdAt":"2026-11-28T23:17:12.441577Z","executedAt":null,"rejectionCode":null,"rejectionMessage":null}
202 in 5.004615s

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-error", "type": "CREDIT", "amount": 100.00, "currency": "MXN"}'
{"id":"257013e3-2225-4138-a9d3-88ee3c6d6df1","accountId":"acc-error","type":"CREDIT","amount":100.00,"currency":"MXN","description":null,"status":"UNKNOWN","providerTransactionId":null,"balanceAfter":null,"createdAt":"2026-11-28T23:17:17.451692Z","executedAt":null,"rejectionCode":null,"rejectionMessage":null}
202
```

Idempotency: the first request executes, a repeat with the same key and the same content (`75` equals `75.00`) replays the stored transaction without calling the provider, and different content with that key is a 409.

```console
$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' -H 'Idempotency-Key: order-42' \
    -d '{"accountId": "acc-123456", "type": "DEBIT", "amount": 75.00, "currency": "MXN"}'
{"id":"db89d4dd-075f-4f84-a38b-5c79e8222704","accountId":"acc-123456","type":"DEBIT","amount":75.00,"currency":"MXN","description":null,"status":"EXECUTED","providerTransactionId":"txn-rbbwkba1fwcx","balanceAfter":5500.00,"createdAt":"2026-11-28T23:17:17.462138Z","executedAt":"2026-11-28T23:17:17Z","rejectionCode":null,"rejectionMessage":null}
201

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' -H 'Idempotency-Key: order-42' \
    -d '{"accountId": "acc-123456", "type": "DEBIT", "amount": 75, "currency": "MXN"}'
{"id":"db89d4dd-075f-4f84-a38b-5c79e8222704","accountId":"acc-123456","type":"DEBIT","amount":75.00,"currency":"MXN","description":null,"status":"EXECUTED","providerTransactionId":"txn-rbbwkba1fwcx","balanceAfter":5500.00,"createdAt":"2026-11-28T23:17:17.462138Z","executedAt":"2026-11-28T23:17:17Z","rejectionCode":null,"rejectionMessage":null}
201

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' -H 'Idempotency-Key: order-42' \
    -d '{"accountId": "acc-123456", "type": "DEBIT", "amount": 80.00, "currency": "MXN"}'
{"detail":"The Idempotency-Key was already used with a different request.","status":409,"title":"Idempotency key reused","code":"IDEMPOTENCY_KEY_REUSED"}
409
```

Validation (no provider call):

```console
$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-123456", "type": "DEBIT", "amount": 10000.01, "currency": "MXN"}'
{"detail":"A DEBIT amount must not exceed 10000.00.","status":422,"title":"Invalid transaction","code":"DEBIT_LIMIT_EXCEEDED"}
422

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-123456", "type": "CREDIT", "amount": 0.50, "currency": "MXN"}'
{"detail":"amount must be greater than 1.00.","status":422,"title":"Invalid transaction","code":"AMOUNT_TOO_LOW"}
422

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-123456", "type": "credit", "amount": 1500.00, "currency": "MXN"}'
{"detail":"type must be CREDIT or DEBIT.","status":400,"title":"Invalid request","code":"INVALID_FIELD_VALUE","field":"type"}
400

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: text/plain' -d 'hello'
{"detail":"The request body must be application/json.","status":415,"title":"Unsupported media type","code":"UNSUPPORTED_MEDIA_TYPE"}
415
```

Provider not reached, then a replay with the same key (recorded on 2026-11-29 with the provider container stopped, then started again). The stopped container does not answer, so the first request ends in a connect timeout after 2 s, is stored as `FAILED` and answers 503. The replay re-attempts the same transaction (spec D20):

```console
$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-failed-1' \
    -d '{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN"}'
{"detail":"The provider was not reached; the transaction was not executed.","status":503,"title":"Provider not reached","code":"PROVIDER_NOT_REACHED","transactionId":"ee035a61-7df2-41ed-9074-fc83f39afda4"}
503

$ docker compose start provider    # then the same request again
{"id":"ee035a61-7df2-41ed-9074-fc83f39afda4","accountId":"acc-123456","type":"CREDIT","amount":1500.00,"currency":"MXN","description":null,"status":"EXECUTED","providerTransactionId":"txn-xtqbytdtpzfs","balanceAfter":5500.00,"createdAt":"2026-11-29T16:51:59.472511Z","executedAt":"2026-11-29T16:52:02Z","rejectionCode":null,"rejectionMessage":null}
201
```

The 400 outputs for `type` (above) and `status` (below) were recorded again on 2026-11-29, when the `detail` sentences changed (spec D21).

Query with filters:

```console
$ curl -s -w '\n%{http_code}\n' 'localhost:8080/transactions?accountId=acc-123456&type=DEBIT&status=EXECUTED&limit=5'
{"items":[{"id":"db89d4dd-075f-4f84-a38b-5c79e8222704","accountId":"acc-123456","type":"DEBIT","amount":75.00,"currency":"MXN","description":null,"status":"EXECUTED","providerTransactionId":"txn-rbbwkba1fwcx","balanceAfter":5500.00,"createdAt":"2026-11-28T23:17:17.462138Z","executedAt":"2026-11-28T23:17:17Z","rejectionCode":null,"rejectionMessage":null}],"page":1,"limit":5,"hasNext":false}
200

$ curl -s -w '\n%{http_code}\n' 'localhost:8080/transactions?status=executed'
{"detail":"status must be given once and be one of PENDING, EXECUTED, REJECTED, UNKNOWN, FAILED.","status":400,"title":"Invalid request","code":"INVALID_QUERY_PARAMETER","field":"status"}
400
```

The mock's request journal (`POST localhost:8089/__admin/requests/count` with `{"method": "POST", "url": "/provider/v1/execute"}`) then reported `"count" : 5`: one call for each of the four outcomes and one for the first keyed request. The replay, the 409 and the validation errors made no provider call. With `docker compose stop postgres`, `POST` and `GET` both answered `503` with `"code":"SERVICE_UNAVAILABLE"`. Both took 2.0 s, the pool's connection timeout (`spring.datasource.hikari.connection-timeout=2000`). This was re-measured after the timeout was lowered from Hikari's 30 s default.
