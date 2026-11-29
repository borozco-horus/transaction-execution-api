# transaction-execution-api

REST API that executes CREDIT/DEBIT transactions against an external provider (simulated with WireMock), stores every outcome in PostgreSQL and sends each transaction to the provider at most once.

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
    participant C as Client
    participant A as API
    participant DB as PostgreSQL
    participant P as Provider
    C->>A: POST /transactions
    A->>A: validate (400, 422)
    A->>DB: insert PENDING, commit
    Note over A,P: no database transaction open
    A->>P: execute, once
    P-->>A: answer, if any
    A->>DB: update if PENDING
    A-->>C: 201, 202 or 503
```

| Provider result | Stored status | HTTP code |
|---|---|---|
| Approved: 200 with a valid `APPROVED` body | `EXECUTED` | 201 |
| Rejected: 4xx or 5xx with a valid `REJECTED` body | `REJECTED` | 201 |
| Timeout or unclear answer: response timeout, dropped connection, redirect, unparseable or contract-breaking response | `UNKNOWN` | 202 |
| Not reached: connection refused, DNS failure or connect timeout on every attempt, or not sent because the circuit was open or the concurrency limit was full | `FAILED` | 503 `PROVIDER_NOT_REACHED` |
| Any result, but the final save failed | stays `PENDING` | 202 |

201 and 202 carry `Location: /transactions/{id}`. A request that may have reached the provider is never retried. Only an attempt that provably sent nothing (connection refused, DNS failure, connect timeout) is tried again inside the same call: at most twice, with a short jittered backoff, and no retry starts unless it can fail again within half of the response timeout ([spec D19](docs/specs/transaction-execution.md#4-decisions-accepted)). A request whose `Idempotency-Key` is already stored inserts nothing: it returns the stored transaction without a provider call, or 409 if the content differs. The one exception is a stored `FAILED` transaction, which nothing was sent for: the replay re-attempts it, and an atomic `UPDATE ... WHERE status = 'FAILED'` lets exactly one of several simultaneous replays call the provider (spec D20). If the final update finds the row no longer `PENDING`, nothing is overwritten and the response follows the stored row ([spec D10](docs/specs/transaction-execution.md#4-decisions-accepted)).

## Why it is safe

- **No double execution:** the `PENDING` row is committed before the call, and a provider POST that may have been sent is never retried; retries and re-attempts happen only when no request left ([ADR 0001](docs/adr/0001-unknown-provider-outcomes.md), spec D9, D19, D20).
- **`UNKNOWN` is not `FAILED`:** `FAILED` only when a test proves the request never left; every doubt is `UNKNOWN` and needs reconciliation ([spec D6](docs/specs/transaction-execution.md#4-decisions-accepted)).
- **Idempotency:** `Idempotency-Key` plus a SHA-256 request hash, inserted atomically under a unique constraint; only the inserting request calls the provider ([ADR 0002](docs/adr/0002-client-idempotency.md)).
- **A slow or failing provider is contained:** at most 50 provider calls are in flight, and a circuit breaker opens on timeouts, dropped connections and 5xx without a valid `REJECTED` body, never on `REJECTED` or 4xx. A call rejected by either was not sent, so it is `FAILED` with 503, and queries keep answering ([spec D14](docs/specs/transaction-execution.md#4-decisions-accepted), [ADR 0001](docs/adr/0001-unknown-provider-outcomes.md)). Database statements time out after 2 s and socket reads after 10 s (spec D15).
- **Exact money:** `BigDecimal` end to end, `NUMERIC(19,2)` in the database, more than 2 decimals rejected, never rounded ([spec A1, A2](docs/specs/transaction-execution.md#3-input-and-data-constraints)).
- **Validation before side effects:** shape (400) and rules R5 to R7 (422) are checked before any insert or provider call ([spec D3](docs/specs/transaction-execution.md#4-decisions-accepted)).
- **Proven by tests:** manual mutations per cycle during development, not automated (no PIT); ten concurrent requests share one key, ten concurrent replays re-attempt a `FAILED` transaction once, and the compose stack runs in CI on amd64 and arm64 ([architecture](docs/architecture.md#test-layers)).

Why PostgreSQL: the design rests on four things a relational database gives directly. An atomic insert under a unique constraint decides which request owns an `Idempotency-Key`. A conditional update with a row count (`WHERE status = 'PENDING'`, `WHERE status = 'FAILED'`) decides which request may store a result or re-attempt. `NUMERIC(19,2)` keeps money exact, and `CHECK` constraints keep status, type and currency valid whatever the application does.

Other design choices: explicit SQL (`JdbcClient`) and Flyway, no JPA, so the atomic insert and the conditional updates stay visible as single statements ([ADR 0003](docs/adr/0003-technology-stack.md#persistence-access-2026-11-28)). Offset pagination without `COUNT(*)`, capped at the 10,000th row, served by two composite indexes and a partial index for `UNKNOWN` and `PENDING` rows, checked on 1,000,000 rows ([evidence](docs/evidence/transaction-query-explain.md)).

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

Errors are RFC 9457 problems with a stable `code` and never echo the sent value. A 400 says which rule was broken in a fixed `detail` chosen by `code` and `field`, for example `type must be CREDIT or DEBIT.` (spec D21). Every response carries `X-Request-Id`: the request's own value when it is a short safe token, otherwise a generated UUID. The same id is in every log line of the request. Full contract: [`docs/openapi.yaml`](docs/openapi.yaml).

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
- `UNKNOWN` and stale `PENDING` rows need manual reconciliation: no reconciliation job or outbox, and no retry of a request that may have been sent. A partial index serves the `status=UNKNOWN` and `status=PENDING` queries that such a job would run.
- While the circuit is open or the concurrency limit is full, valid transactions are refused with 503 and stored as `FAILED`; a replay with the same `Idempotency-Key` re-attempts it, and a request without a key has to be sent again as a new transaction. The limit and the breaker thresholds are unmeasured defaults, and the circuit state is visible only in the log.
- The retry of a call that was not sent uses fixed, unmeasured numbers (3 attempts, waits of up to 100 and 200 ms). With the default timeouts (connect 2 s, response 5 s) a connect timeout is not retried, because a second attempt would not fit in half of the response timeout; refused connections and DNS failures are. Three refused attempts count as three breaker failures, and the JDK client may try the TCP connection twice inside one attempt. The number of attempts is not stored, and a re-attempted `FAILED` transaction keeps its first `createdAt`. If the database applies the re-attempt update but its answer is lost, the row stays `PENDING` without a provider call and needs reconciliation.
- Offset pagination stops at the 10,000th row (`page` × `limit`) and can shift rows under concurrent inserts; keyset pagination is future work. Other `status` values and `type` without `accountId` have no index.
- A statement that exceeds the 2 s timeout answers 500, not 503. The 10 s socket timeout also applies to Flyway, so a longer migration statement fails start-up unless `DB_SOCKET_TIMEOUT_SECONDS` is raised. V3 builds its index with a plain `CREATE INDEX`, which blocks writes on a large table.
- Logs never contain exception messages, because database and driver messages can echo row values: an unexpected error logs its types, the SQLState and the root cause's stack frames, and every `UNKNOWN` outcome logs one WARN line with the transaction id and the cause type. Diagnosing from logs alone is harder for it.
- No metrics or tracing, only a health endpoint and a request id; the pool waits at most 2 s and its size is not tuned.
- The provider mock is static: `balance` is always 5500.00 and no account state is kept.
- The OpenAPI file is hand-written (checked by `OpenApiDocumentTest`, not generated) and omits Spring's generic 404, 405 and 406.

More limits (pool exhaustion, image build, Tomcat coupling): [`docs/operations.md`](docs/operations.md#further-limits).

## Use of AI

Built with Claude Code (Anthropic) from the owner's prompts. Claude Code drafted the spec, the ADRs, the architecture and the code. The owner used a separate Claude chat as an advisor that reviewed each Claude Code report and wrote the next prompt with the owner. The owner approved every decision labeled DECISION in the spec, every ADR (including exceptions such as PostgreSQL 18.7 instead of 19.0), every new dependency, every commit and every merge, and is responsible for every line delivered.

- **Architect session (Claude Code):** turned the prompts into spec items, ADRs and one branch per feature; briefed each TDD cycle, reviewed every diff, made the commits and opened the pull requests.
- **Developer subagent:** implemented one cycle at a time, test first, showing the real red before each production change. When a test passed without a production change, it proved the test's value with manual mutations, made by bash scripts that copy, mutate, run, restore and check with `cmp`/`sha1sum`. Mutation testing is not automated (no PIT).
- **Blind spec-reviewer subagent:** got only the spec and the diff, ignored the author's claims, and reported evidence-backed findings against the acceptance criteria on the feature branches; real findings were fixed in follow-up commits.
- **Guardrails:** `.claude/settings.json` denies force-pushes, pushes to `main` and `gh pr merge`, and asks before `git merge`, `rebase`, `reset`, `rm` and edits to protected files (`CLAUDE.md`, `.claude/**`, `pom.xml`, workflows, `scripts/verify.sh`).
