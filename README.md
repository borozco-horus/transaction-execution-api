# transaction-execution-api

REST API that executes CREDIT/DEBIT transactions against an external provider (simulated with WireMock), stores every outcome in PostgreSQL and calls the provider at most once per transaction.

[![CI](https://img.shields.io/github/actions/workflow/status/borozco-horus/transaction-execution-api/verify.yml?branch=main&label=CI)](https://github.com/borozco-horus/transaction-execution-api/actions/workflows/verify.yml)
![Java 25](https://img.shields.io/badge/Java-25-blue)
![Spring Boot 4.2](https://img.shields.io/badge/Spring_Boot-4.2-blue)
![PostgreSQL 18.7](https://img.shields.io/badge/PostgreSQL-18.7-blue)
![Docker Compose](https://img.shields.io/badge/Docker-Compose-blue)

## Quickstart

Requires Docker with Compose v2.

```console
$ cp .env.example .env      # placeholder values; change the password
$ docker compose up -d --build --wait
$ curl -s -w '\n%{http_code}\n' -X POST localhost:8080/transactions -H 'Content-Type: application/json' \
    -d '{"accountId": "acc-123456", "type": "CREDIT", "amount": 1500.00, "currency": "MXN", "description": "Transferencia recibida"}'
{"id":"fa79c1f1-3644-4a42-8031-e5a2ac074c0d","accountId":"acc-123456","type":"CREDIT","amount":1500.00,"currency":"MXN","description":"Transferencia recibida","status":"EXECUTED","providerTransactionId":"txn-puweglz5ftpp","balanceAfter":5500.00,"createdAt":"2026-11-28T23:17:12.340572Z","executedAt":"2026-11-28T23:17:12Z","rejectionCode":null,"rejectionMessage":null}
201
```

![Terminal demo: compose up, a 201 EXECUTED, an idempotent replay, a 409 and a 202 UNKNOWN](docs/demo.gif)

The GIF is recorded from [`docs/demo.tape`](docs/demo.tape) with [VHS](https://github.com/charmbracelet/vhs); the commands in it really run. More requests with their real outputs (every outcome, idempotency, validation, queries) and the mock's `accountId` table: [`docs/demo.md`](docs/demo.md). Services, ports, troubleshooting and tested environments: [`docs/operations.md`](docs/operations.md).

## How `POST /transactions` works

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as API controller
    participant U as ExecuteTransaction
    participant DB as PostgreSQL
    participant P as Provider
    C->>A: POST /transactions, optional Idempotency-Key
    A->>A: validate body shape and key (400)
    A->>U: execute
    U->>U: validate scale and range (400), rules R5 to R7 (422)
    U->>DB: INSERT PENDING row and commit (with a key, ON CONFLICT DO NOTHING)
    alt key already stored, 0 rows inserted
        U->>DB: SELECT by key and compare request hashes
        U-->>A: same hash, stored transaction. Other hash, 409. Flow ends here, no provider call
    end
    Note over U,P: no database transaction is open during the call
    U->>U: provider adapter checks its concurrency limit and circuit breaker
    U->>P: POST /provider/v1/execute, once, no retry, no redirects
    alt valid APPROVED
        P-->>U: 200 with a valid APPROVED body = EXECUTED
    else valid REJECTED
        P-->>U: 4xx or 5xx with a valid REJECTED body = REJECTED
    else any other response
        P-->>U: other status, 3xx, unparseable or contract-breaking body = UNKNOWN
    else no response
        U->>U: response or connect timeout, dropped connection, adapter error = UNKNOWN
    else request never left
        U->>U: connection refused, DNS failure, limit full or circuit open = FAILED
    end
    U->>DB: UPDATE ... WHERE id = :id AND status = 'PENDING'
    alt one row updated
        U-->>A: EXECUTED, REJECTED, UNKNOWN or FAILED
    else update fails, or no row matched and the re-read fails or is still PENDING
        U-->>A: PENDING
    else no row matched, row already final
        U-->>A: persisted status, nothing overwritten
    end
    A-->>C: 201 or 202 with Location, or 503, by status
```

| Status | HTTP | When |
|---|---|---|
| `EXECUTED` | 201 | The provider answered 200 with a valid `APPROVED` body. |
| `REJECTED` | 201 | The provider answered 4xx or 5xx with a valid `REJECTED` body. |
| `UNKNOWN` | 202 | Any doubt: response timeout, connect timeout, dropped connection, redirect, unparseable or contract-breaking response. |
| `FAILED` | 503 `PROVIDER_NOT_REACHED` | The request provably never left: connection refused, DNS failure, or the adapter did not send it because its concurrency limit was full or its circuit was open. |
| `PENDING` | 202 | The final save failed, or matched no row and the row could not be re-read or is still `PENDING`. |

## Why it is safe

- **No double execution:** the `PENDING` row is committed before the call, and the provider POST is never retried ([ADR 0001](docs/adr/0001-unknown-provider-outcomes.md), spec D9).
- **`UNKNOWN` is not `FAILED`:** `FAILED` only when a test proves the request never left; every doubt is `UNKNOWN` and needs reconciliation ([spec D6](docs/specs/transaction-execution.md#4-decisions-accepted)).
- **Idempotency:** `Idempotency-Key` plus a SHA-256 request hash, inserted atomically under a unique constraint; only the inserting request calls the provider ([ADR 0002](docs/adr/0002-client-idempotency.md)).
- **A slow or failing provider is contained:** at most 50 provider calls are in flight, and a circuit breaker opens on timeouts, dropped connections and 5xx without a valid `REJECTED` body, never on `REJECTED` or 4xx. A call rejected by either was not sent, so it is `FAILED` with 503, and queries keep answering ([spec D14](docs/specs/transaction-execution.md#4-decisions-accepted), [ADR 0001](docs/adr/0001-unknown-provider-outcomes.md)). Database statements time out after 2 s and socket reads after 10 s (spec D15).
- **Exact money:** `BigDecimal` end to end, `NUMERIC(19,2)` in the database, more than 2 decimals rejected, never rounded ([spec A1, A2](docs/specs/transaction-execution.md#3-input-and-data-constraints)).
- **Validation before side effects:** shape (400) and rules R5 to R7 (422) are checked before any insert or provider call ([spec D3](docs/specs/transaction-execution.md#4-decisions-accepted)).
- **Proven by tests:** tests that passed without a production change were mutation-checked, ten concurrent requests share one key, and the compose stack runs in CI on amd64 and arm64 ([architecture](docs/architecture.md#test-layers)).

Design choices: PostgreSQL with explicit SQL (`JdbcClient`) and Flyway, no JPA, so the atomic insert and the conditional update stay visible as single statements ([ADR 0003](docs/adr/0003-technology-stack.md#persistence-access-2026-11-28)). Offset pagination without `COUNT(*)`, capped at the 10,000th row, served by two composite indexes and a partial index for `UNKNOWN` and `PENDING` rows, checked on 1,000,000 rows ([evidence](docs/evidence/transaction-query-explain.md)).

## Layers

```mermaid
flowchart TB
    api["api<br/>controller, error mapping"]
    infra["infrastructure<br/>JDBC repository, HTTP provider client"]
    subgraph application
        uc["use cases<br/>ExecuteTransaction, QueryTransactions"]
        repo[/"port: TransactionRepository"/]
        prov[/"port: TransactionProvider"/]
    end
    domain["domain<br/>Transaction, money rules R5 to R7"]
    api --> uc
    uc --> repo
    uc --> prov
    infra -. implements .-> repo
    infra -. implements .-> prov
    application --> domain
```

`api` and `infrastructure` may also use `domain` types. ArchUnit enforces these rules ([architecture](docs/architecture.md#layers)).

## API

| Request | Result |
|---|---|
| `POST /transactions` | 201, 202 or 503 as above, with `Location: /transactions/{id}` on 201 and 202; 400, 409, 415, 422; 503 `SERVICE_UNAVAILABLE` when the database is down before the insert; 500 |
| `GET /transactions/{id}` | 200 with the same body as `POST`, in any status; 400 `INVALID_TRANSACTION_ID`, 404 `TRANSACTION_NOT_FOUND`, 500, 503 |
| `GET /transactions?accountId=&status=&type=&page=&limit=` | 200 `{items, page, limit, hasNext}`, newest first; 400 (also when `page` × `limit` exceeds 10,000), 500, 503 |
| `GET /actuator/health` | 200 `{"status":"UP"}`, or 503 when the database check fails. Operational, not in the OpenAPI file; no other Actuator endpoint is exposed. |

Errors are RFC 9457 problems with a stable `code` and never echo the sent value. Every response carries `X-Request-Id`: the request's own value when it is a short safe token, otherwise a generated UUID. The same id is in every log line of the request. Full contract: [`docs/openapi.yaml`](docs/openapi.yaml).

## Run locally and test

Requires JDK 25 and Docker. Details and variables: [`docs/operations.md`](docs/operations.md#local-run-app-on-the-jvm).

```sh
docker compose up -d --wait postgres provider   # database and provider mock only
set -a && . ./.env && set +a                    # load the variables from .env
./mvnw spring-boot:run                          # run the app on the JVM
./scripts/verify.sh                             # format check, unit, architecture and integration tests
```

## Known limits

- No authentication or authorization; idempotency keys are global and never expire, and requests without a key are not deduplicated.
- `UNKNOWN` and stale `PENDING` rows need manual reconciliation: no reconciliation job, outbox or retry. A partial index serves the `status=UNKNOWN` and `status=PENDING` queries that such a job would run.
- While the circuit is open or the concurrency limit is full, valid transactions are refused with 503 and stored as `FAILED`; a client that sent an `Idempotency-Key` needs a new key to try again. The limit and the breaker thresholds are unmeasured defaults, and the circuit state is visible only in the log.
- Offset pagination stops at the 10,000th row (`page` × `limit`) and can shift rows under concurrent inserts; keyset pagination is future work. Other `status` values and `type` without `accountId` have no index.
- A statement that exceeds the 2 s timeout answers 500, not 503. The 10 s socket timeout also applies to Flyway, so a longer migration statement fails start-up unless `DB_SOCKET_TIMEOUT_SECONDS` is raised. V3 builds its index with a plain `CREATE INDEX`, which blocks writes on a large table.
- No metrics or tracing, only a health endpoint and a request id; the pool waits at most 2 s and its size is not tuned.
- The provider mock is static: `balance` is always 5500.00 and no account state is kept.
- The OpenAPI file is hand-written (checked by `OpenApiDocumentTest`, not generated) and omits Spring's generic 404, 405 and 406.

More limits (pool exhaustion, image build, Tomcat coupling): [`docs/operations.md`](docs/operations.md#further-limits).

## Workflow

GitHub Flow: short-lived branches off `main`, one pull request per change, merged after CI is green and the owner reviews it.
Git Flow's `develop` and release branches suit scheduled releases of several versions; a single continuously deliverable service does not need them.

## Use of AI

Built with Claude Code (Anthropic) from the owner's prompts. Claude Code drafted the spec, the ADRs, the architecture and the code. The owner used a separate Claude chat as an advisor that reviewed each Claude Code report and wrote the next prompt with the owner. The owner approved every decision labeled DECISION in the spec, every ADR (including exceptions such as PostgreSQL 18.7 instead of 19.0), every new dependency, every commit and every merge, and is responsible for every line delivered.

- **Architect session (Claude Code):** turned the prompts into spec items, ADRs and one branch per feature; briefed each TDD cycle, reviewed every diff, made the commits and opened the pull requests.
- **Developer subagent:** implemented one cycle at a time, test first, showing the real red before each production change. When a test passed without a production change, it proved the test's value with mutations, made by bash scripts that copy, mutate, run, restore and check with `cmp`/`sha1sum`.
- **Blind spec-reviewer subagent:** got only the spec and the diff, ignored the author's claims, and reported evidence-backed findings against the acceptance criteria on the feature branches; real findings were fixed in follow-up commits.
- **Guardrails:** `.claude/settings.json` denies force-pushes, pushes to `main` and `gh pr merge`, and asks before `git merge`, `rebase`, `reset`, `rm` and edits to protected files (`CLAUDE.md`, `.claude/**`, `pom.xml`, workflows, `scripts/verify.sh`).
