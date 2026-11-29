# transaction-execution-api

REST API that executes CREDIT/DEBIT transactions against an external provider, stores the outcome in PostgreSQL and lets clients query stored transactions. The provider is simulated with WireMock.

- Requirements and acceptance criteria: [`docs/specs/transaction-execution.md`](docs/specs/transaction-execution.md)
- Architecture: [`docs/architecture.md`](docs/architecture.md)
- Decisions: [`docs/adr/`](docs/adr/)
- API description: [`docs/openapi.yaml`](docs/openapi.yaml) (OpenAPI 3.1)

Stack: Java 25, Spring Boot 4.2.0 (Spring MVC, `RestClient`, `JdbcClient`), Flyway, PostgreSQL 18.7, Maven wrapper. Exact versions: [ADR 0003](docs/adr/0003-technology-stack.md).

## Run

### With Docker Compose (app, database and provider mock)

Requires Docker with Compose v2.

```sh
cp .env.example .env      # placeholder values; change the password
docker compose up -d --build --wait
```

This starts three services, with every port bound to `127.0.0.1` (host ports are set in `.env`):

| Service | Host port | What it is |
|---|---|---|
| `app` | `APP_PORT` (8080) | This API, built by the multi-stage [`Dockerfile`](Dockerfile). It runs as a non-root user, and its base images are pinned by digest. Configuration comes from the environment only. |
| `postgres` | `POSTGRES_PORT` (5432) | PostgreSQL 18.7. Flyway applies the migrations when the app starts. |
| `provider` | `PROVIDER_PORT` (8089) | WireMock 3.13.2 serving `POST /provider/v1/execute`. The image is built by [`wiremock/Dockerfile`](wiremock/Dockerfile), which copies in [`wiremock/mappings`](wiremock/mappings), so `--build` picks up changed stubs. |

Each service has a healthcheck, and `--wait` returns only when all three are healthy. The app's healthcheck calls `GET /transactions?limit=1`, so it also checks the database. The provider is healthy only once at least one stub is loaded, so a mock without stubs stops `up` instead of turning every transaction into `UNKNOWN`.

`docker compose` stops before creating any container if `.env` is missing or a key is empty, and it names the key (`required variable APP_PORT is missing a value`).

If a host port is taken, `up` fails with `Bind for 127.0.0.1:8080 failed: port is already allocated`. Pick free ports in `.env`, for example `APP_PORT=18080` and `PROVIDER_PORT=18089`, run `docker compose up -d --wait` again and use those ports in the curl commands. For the local run below, also change the port in `DB_URL` when you change `POSTGRES_PORT`, and in `PROVIDER_BASE_URL` when you change `PROVIDER_PORT`.

Tested on 2026-11-28 on Linux amd64 with Docker 29.9.2 and Compose v5.6.1:
- Five cold starts in a row (`down -v`, then `up -d --build --wait`), each healthy in about 11 s and answering 201.
- A cold start with the app limited to 1 CPU and 768 MB: the JVM saw both limits and its heap ceiling was 576 MiB (`-XX:MaxRAMPercentage=75`). Spring started in 3.0 s and used 156 MiB after 50 requests.
- With 0.5 CPU, Spring started in 6.1 s.
- `docker compose build --no-cache` from a fresh clone, on an empty BuildKit builder.
- A checkout with `core.autocrlf=true`.
- A clone made with `umask 027`.
- `docker compose restart app`, and stopping and starting `postgres` while the app runs (503 while it is down, then 2xx with no manual step).

On every pull request, CI runs the same `cp .env.example .env` and `docker compose up -d --build --wait` on `ubuntu-latest` (x86-64) and `ubuntu-24.04-arm` (arm64). It then checks a 201 `EXECUTED`, a 201 `REJECTED` and a 200 query. No macOS or Windows host was tested.

The provider mock chooses its outcome by `accountId`:

| `accountId` | Provider answer | API result |
|---|---|---|
| `acc-rejected` | 422 `REJECTED` / `INSUFFICIENT_FUNDS` | 201 `REJECTED` |
| `acc-slow` | 200 `APPROVED` after 7 s (the response timeout is 5 s) | 202 `UNKNOWN` |
| `acc-error` | 500 with a non-JSON body | 202 `UNKNOWN` |
| any other | 200 `APPROVED`, random `txn-…` id, `balance` 5500.00 | 201 `EXECUTED` |

`ProviderMockMappingsIT` runs the app against these same mapping files.

Stop with `docker compose down`, or `docker compose down -v` to also delete the database volume.

### Locally (app on the JVM)

Requires JDK 25. Start the database and the provider mock with Compose, then run the app with the variables from `.env`:

```sh
docker compose up -d --wait postgres provider
set -a && . ./.env && set +a
./mvnw spring-boot:run
```

| Variable | Meaning |
|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | JDBC connection |
| `PROVIDER_BASE_URL` | Provider base URL. It is required, and the app does not start without a valid absolute http(s) URL. |
| `TRANSACTIONS_PROVIDER_CONNECT_TIMEOUT`, `TRANSACTIONS_PROVIDER_RESPONSE_TIMEOUT` | Optional. Defaults are `2s` and `5s` (spec A6). |

## Test

```sh
./scripts/verify.sh       # Spotless check, unit + architecture tests (Surefire), integration tests (Failsafe)
./mvnw spotless:apply     # fix formatting
```

Docker is required: the integration tests start PostgreSQL 18.7 with Testcontainers and the provider with an in-process WireMock. `verify.sh` fails if any test is skipped or if a required suite runs zero tests. CI runs it on every pull request and on pushes to `main`. On pull requests CI also runs the compose smoke test on x86-64 and arm64 (see above) and [`scripts/check-migrations.sh`](scripts/check-migrations.sh), which fails if a migration that already exists on `main` was changed.

Test layers:
- Unit tests cover the domain rules, the use cases (with an in-memory repository and a recording provider), the request hash, query parameter parsing and the OpenAPI document (`OpenApiDocumentTest` checks it against the code).
- ArchUnit tests enforce the layer rules in `docs/architecture.md`.
- Integration tests cover HTTP end to end against real PostgreSQL and WireMock. They include provider timeouts, dropped connections and redirects, ten concurrent requests with one idempotency key, and a database that is down.

## API

Full contract, including every status code and problem `code`: [`docs/openapi.yaml`](docs/openapi.yaml).

| Request | Result |
|---|---|
| `POST /transactions` (optional `Idempotency-Key` header) | 201 `EXECUTED` or `REJECTED`, 202 `UNKNOWN` or `PENDING`, 503 `PROVIDER_NOT_REACHED` (FAILED) or `SERVICE_UNAVAILABLE`, 400, 409, 415, 422, 500 |
| `GET /transactions?accountId=&status=&type=&page=&limit=` | 200 page `{items, page, limit, hasNext}`, 400, 500, 503 |

Errors are RFC 9457 problems (`application/problem+json`) with a stable `code`, plus `field` when one field is at fault. They never echo the value that was sent.

### Start-up check (real outputs)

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
{"detail":"The request is not valid.","status":400,"title":"Invalid request","code":"INVALID_FIELD_VALUE","field":"type"}
400

$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: text/plain' -d 'hello'
{"detail":"The request body must be application/json.","status":415,"title":"Unsupported media type","code":"UNSUPPORTED_MEDIA_TYPE"}
415
```

Query with filters:

```console
$ curl -s -w '\n%{http_code}\n' 'localhost:8080/transactions?accountId=acc-123456&type=DEBIT&status=EXECUTED&limit=5'
{"items":[{"id":"db89d4dd-075f-4f84-a38b-5c79e8222704","accountId":"acc-123456","type":"DEBIT","amount":75.00,"currency":"MXN","description":null,"status":"EXECUTED","providerTransactionId":"txn-rbbwkba1fwcx","balanceAfter":5500.00,"createdAt":"2026-11-28T23:17:17.462138Z","executedAt":"2026-11-28T23:17:17Z","rejectionCode":null,"rejectionMessage":null}],"page":1,"limit":5,"hasNext":false}
200

$ curl -s -w '\n%{http_code}\n' 'localhost:8080/transactions?status=executed'
{"detail":"The request is not valid.","status":400,"title":"Invalid request","code":"INVALID_QUERY_PARAMETER","field":"status"}
400
```

The mock's request journal (`POST localhost:8089/__admin/requests/count` with `{"method": "POST", "url": "/provider/v1/execute"}`) then reported `"count" : 5`: one call for each of the four outcomes and one for the first keyed request. The replay, the 409 and the validation errors made no provider call. With `docker compose stop postgres`, `POST` and `GET` both answered `503` with `"code":"SERVICE_UNAVAILABLE"`. Both took 2.0 s, the pool's connection timeout (`spring.datasource.hikari.connection-timeout=2000`). This was re-measured after the timeout was lowered from Hikari's 30 s default.

## Design decisions

- **Persistence: PostgreSQL with explicit SQL (`JdbcClient`) and Flyway, no JPA** ([ADR 0003](docs/adr/0003-technology-stack.md#persistence-access-2026-11-28)). The flow depends on things a relational database enforces in one statement: an atomic insert guarded by a unique constraint on the idempotency key, a conditional `UPDATE … WHERE status = 'PENDING'` whose row count matters, exact `NUMERIC(19,2)` money and `CHECK` constraints on status, type and currency. Explicit SQL keeps those two statements visible. Composite indexes on `(account_id, created_at DESC, id DESC)` and `(created_at DESC, id DESC)` serve the query endpoint. The [EXPLAIN ANALYZE evidence](docs/evidence/transaction-query-explain.md) on 1,000,000 rows shows they are used.
- **Insert `PENDING` before calling the provider** ([ADR 0001](docs/adr/0001-unknown-provider-outcomes.md)). The provider call has a side effect we cannot undo. Committing a `PENDING` row first means every call the provider may have executed has a local record, even if the process crashes. The provider call runs outside any database transaction, so no connection is held during the remote call. The final status is written only while the row is still `PENDING`.
- **No automatic retries (R15)** (ADR 0001, spec D9). The provider contract has no idempotency key and no status query. Retrying after a timeout or a 5xx could execute the transaction twice, and a double debit is worse than an unknown outcome. The client has explicit timeouts (2 s connect, 5 s response, configurable) and follows no redirects. Tests prove it sends exactly one request. A circuit breaker was also left out (spec non-goals).
- **`UNKNOWN` vs `FAILED`** (ADR 0001, spec D6). `FAILED` (503 `PROVIDER_NOT_REACHED`) is used only when a test proves the request never left, which is the case for connection refused and DNS failure. Every doubtful case is `UNKNOWN` (202): response timeout, dropped connection, an unparseable or contract-breaking response, a 5xx without a valid `REJECTED` body, a redirect, and a connect timeout. `UNKNOWN` means "may have executed" and needs reconciliation. It is never reported as a failure.
- **Idempotency** ([ADR 0002](docs/adr/0002-client-idempotency.md), spec D8, A9). The optional `Idempotency-Key` header (1 to 64 printable ASCII characters) is stored with a SHA-256 hash of the canonical request in the same atomic insert. The unique constraint is the only arbiter between concurrent requests, and only the request that inserted the row calls the provider. With the same key and the same content, the stored transaction is replayed with its current status code. Different content returns 409. Requests without a key are not deduplicated.
- **Offset pagination** (spec D7, D11). `page` (from 1) and `limit` (1 to 100, default 20). `hasNext` comes from fetching `limit + 1` rows, so there is no `COUNT(*)`. Rows are ordered by `createdAt` desc, then `id` desc. Unknown or repeated parameters are 400, so a misspelled filter never returns unfiltered data. Limits: the cost grows with the offset (offset 500,000 walked 500,021 index entries, about 200 ms in the evidence), and concurrent inserts can shift rows between pages. Keyset pagination would fix both and is left as future work.
- **Validation before any side effect** (spec D3). Request shape errors are 400, business rules R5 to R7 are 422, and both are checked before any insert or provider call. Amounts are `BigDecimal` end to end: scale above 2 is rejected, never rounded, and amounts are serialized with scale 2.
- **Layers** ([architecture](docs/architecture.md)). `domain` → `application` (use cases, `TransactionRepository` and `TransactionProvider` ports) ← `infrastructure` (JDBC, HTTP client) and `api` (controller, ProblemDetail mapping). ArchUnit enforces the layer rules, so the use cases reach the HTTP client and the database only through the two ports.

## Known limits

- No authentication or authorization. The idempotency key scope is global, so a 409 deliberately reveals nothing about the other request.
- `UNKNOWN` and stale `PENDING` transactions need manual reconciliation. There is no reconciliation job, outbox, retry or circuit breaker.
- Idempotency keys never expire.
- Offset pagination limits are described above. A `status` or `type` filter without `accountId` has no dedicated index.
- The pool waits at most 2 s for a connection. With the database down, a request answers 503 within about 2 s. When the pool is exhausted, a request also fails after 2 s: with 503 before the PENDING insert, or with 202 PENDING if the final save gets no connection (spec D10). The pool size is Hikari's default and is not tuned.
- No metrics, tracing or health endpoint: Actuator is not included. The compose healthcheck uses `GET /transactions?limit=1`.
- The provider mock is static: `balance` is always 5500.00 and no account state is kept.
- The image build skips tests, because they run in `verify.sh`. The CI smoke test checks three requests, not the full README sequence.
- The OpenAPI file is hand-written. `OpenApiDocumentTest` checks its paths, status codes, problem codes and schemas against the code, but it is not generated from the controllers. Spring's generic 404, 405 and 406 responses are not described.
- An undecodable query string is mapped to 400 through a Tomcat exception type. Changing the servlet container would turn it back into a 500.

## Workflow

GitHub Flow: short-lived branches off `main`, one pull request per change, merged after CI is green and the owner reviews it. Git Flow's `develop` and release branches suit scheduled releases of several versions. A single continuously deliverable service does not need them.

## Use of AI

Built with Claude Code (Anthropic) from the owner's prompts. Claude Code drafted the spec, the ADRs, the architecture and the code. The owner used a separate Claude chat as an advisor: it reviewed each Claude Code report and wrote the next prompt with the owner. The owner approved every decision, commit and merge.

- **Architect session (Claude Code).** It turned the prompts into spec items, ADRs and one branch per feature. It briefed each TDD cycle, reviewed every diff, made the commits and opened the pull requests.
- **Developer subagent.** It implemented one cycle at a time, test first. It showed the real red before each production change. When a test passed without a production change, it proved the test's value with mutations, made by bash scripts that copy, mutate, run, restore and check with `cmp`/`sha1sum`.
- **Blind spec-reviewer subagent.** It got only the spec and the diff, ignored the author's claims, and reported evidence-backed findings against the acceptance criteria. It ran on the feature branches, and real findings were fixed in follow-up commits.
- **Guardrails.** `.claude/settings.json` denies force-pushes, pushes to `main` and `gh pr merge`. It asks before `git merge`, `rebase`, `reset`, `rm` and edits to protected files (`CLAUDE.md`, `.claude/**`, `pom.xml`, workflows, `scripts/verify.sh`).
- **The owner (human).** Wrote the prompts with the advisor chat. Approved every decision labeled DECISION in the spec, every ADR (including exceptions such as PostgreSQL 18.7 instead of 19.0), every new dependency, every commit and every merge. The owner is responsible for every line delivered.
