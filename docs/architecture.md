# Architecture

Single deployable Spring Boot service on Java 25 with one PostgreSQL database. Commands and queries are separated in code over the same table (ADR 0004); there is no separate read model, Kafka, Kubernetes or microservices.

## Layers

Base package and groupId are `transactions`; no reverse-domain prefix because the project has no domain to derive one from.

| Layer | Contains | May depend on |
|---|---|---|
| `domain` | Transaction model, status, type, `MoneyAmount` (scale and range of a `NUMERIC(19,2)` value), `accountId` rules (D13), amount scale and normalization (A1), money rules (R5 to R7) | Java standard library only |
| `application.command` | `ExecuteTransactionCommand` and its handler, ports `TransactionCommandRepository` and `TransactionProvider`, request hash | `domain` |
| `application.query` | `GetTransactionByIdQuery`, `ListTransactionsQuery` and their handlers, port `TransactionQueryRepository`, filter and page types | `domain` |
| `infrastructure` | `infrastructure.persistence` (JDBC command and query adapters with explicit SQL), `infrastructure.provider` (HTTP client adapter with its concurrency limit and circuit breaker, spec D14; `ProviderConfiguration` builds the HTTP client and the breaker, `ProviderResponseParser` classifies responses), `infrastructure.config` (handler wiring) | `application`, `domain` |
| `api` | Command and query controllers; `api.request` (request DTO, query parameters, header and path parsing), `api.response`, `api.error` (`ApiExceptionHandler` maps exceptions; `RequestError` and `BadRequestProblems` hold the 400 codes and texts, `ViolationProblems` one row per domain violation, `ErrorLogDescription` what a log line may say about an error), `api.config` (CORS, JSON coercion, request id filter D18) | `application`, `domain` |

Dependency direction: `api` -> `application` -> `domain`, `infrastructure` -> `application` -> `domain`. Nothing depends on `api` or `infrastructure` except the Spring Boot main class in the base package. `application.command` and `application.query` do not depend on each other.

- `domain` does not depend on Spring, JDBC or HTTP.
- `application` does not depend on `api` or `infrastructure` and does not use `@Transactional`. Each repository port operation runs in its own short transaction inside the adapter.
- Ports exist only for the provider and the two repositories. Other collaborators are concrete classes. Handlers are plain classes wired by `infrastructure.config.HandlerConfiguration`, so `application` stays free of Spring.
- SQL and row mapping stay in `infrastructure.persistence`. There are no persistence entities: rows map directly to domain types (ADR 0003, Persistence access).

## Naming conventions
One pattern per role; `ArchitectureTest` checks the ones marked with *.

| Role | Pattern | Package |
|---|---|---|
| Command* | `<Verb><Noun>Command`, a record | `application.command` |
| Query* | `<Get\|List><Noun>Query`, a record | `application.query` |
| Handler* | `<same name>Handler` with one public method, `handle` | same as its command or query |
| Outbound port | `Transaction<Command\|Query>Repository`, `TransactionProvider` | the side that uses it |
| Adapter* | `Jdbc<Port>`, `Http<Port>` | `infrastructure.persistence`, `infrastructure.provider` |
| Controller* | `Transaction<Command\|Query>Controller` | `api` |
| Request parsing | `<X>Request` (body), `<X>Parameters`, `<X>Header`, `<X>Path`, each with a static `parse` or `toCommand` | `api.request` |
| Response | `<X>Response` with a static `from` | `api.response` |
| Spring configuration* | `<Topic>Configuration`, `<Topic>Properties` | the layer that owns it |
| Tests | `<Class>Test` (unit), `<Class>IT` (adapter), `<Feature>ApiIT` (end to end) | same package as the class |

## Execute flow (ADR 0001, ADR 0002)
1. `TransactionCommandController` validates the request shape, then the `Idempotency-Key` header (400), and maps both to an `ExecuteTransactionCommand`.
2. `domain` rejects an amount with more than 2 decimals after stripping trailing zeros, normalizes it to scale 2 without rounding, then applies business rules (spec D3 order). `api` translates `INVALID_AMOUNT_SCALE` to 400 and the R5 to R7 violations to 422.
3. `ExecuteTransactionHandler` inserts the PENDING row, with idempotency key and request hash when present, in one atomic insert. On a key unique violation only, it reads the existing row and compares hashes; that request does not call the provider, unless the stored transaction is `FAILED` and this request wins the conditional update that puts it back to `PENDING` (spec D20).
4. The request that inserted the row, or that won the re-attempt, calls `TransactionProvider` outside any database transaction. The adapter does not follow redirects and never repeats a request that may have been sent. Before sending, it checks its concurrency limit and its circuit breaker; a call rejected by either returns `NotReached` without a request (spec D14). An attempt that failed before any byte left (connection refused, DNS failure, connect timeout) is tried again at most twice, within a time bound (spec D19).
5. `ExecuteTransactionHandler` stores the final status with an update conditional on the row still being PENDING. If no row matches, it re-reads the row and responds from the persisted status (spec D10).

## Query flow
`GET /transactions` goes through `TransactionQueryController` and `ListTransactionsHandler` to a paged query on `TransactionQueryRepository` (offset, `limit + 1` rows, no count), ordered by `created_at desc, id desc` and backed by the indexes in spec D11. `page` × `limit` is capped at 10,000 (spec D16). `GET /transactions/{id}` goes through `GetTransactionByIdHandler` and reads one row by primary key (spec D12); a missing row is a `TransactionNotFoundException`, answered as 404 by the error handler.

## Verification
`src/test/java/transactions/ArchitectureTest.java` (ArchUnit, production classes only) enforces the layer dependencies above, no `@Transactional` in `application`, `java.sql` and `org.springframework.jdbc` used only in `infrastructure.persistence`, Tomcat and Catalina classes used only by `api.error.ApiExceptionHandler`, `java.sql.SQLException` also allowed in `api.error.ErrorLogDescription` and nowhere else outside persistence (it reads the SQLState for the error log, spec D18), and no `double`/`float`/`Double`/`Float` fields. `productionClassesResideInKnownLayers` requires every production class other than the main class to be in `domain`, `application`, `infrastructure` or `api`, so a misspelled package (in code or in a rule) fails as soon as a class exists. The Spring Boot main class is excluded explicitly from the "nothing depends on api or infrastructure" rule. It also enforces the command/query separation and the naming conventions below. "Ports only for the provider and the repositories" is enforced by review only. The match between the Flyway schema and the adapter's SQL is tested by integration tests against real PostgreSQL (Testcontainers).

### Test layers
- Unit tests cover the domain rules, the handlers (with in-memory repositories and a recording provider), the request hash, query parameter parsing and the OpenAPI document (`OpenApiDocumentTest` checks it against the code).
- ArchUnit tests enforce the layer rules above.
- Integration tests cover HTTP end to end against real PostgreSQL and WireMock. They include provider timeouts, dropped connections and redirects, ten concurrent requests with one idempotency key, and a database that is down.

`scripts/verify.sh` runs the Spotless check, the unit and architecture tests (Surefire) and the integration tests (Failsafe). Docker is required: the integration tests start PostgreSQL 18.7 with Testcontainers and the provider with an in-process WireMock. It fails if any test is skipped or if a required suite runs zero tests. CI runs it on every pull request and on pushes to `main`. On pull requests CI also runs the compose smoke test on x86-64 and arm64 ([operations](operations.md#tested-environments-and-resource-limits)) and `scripts/check-migrations.sh`, which fails if a migration that already exists on `main` was changed.

### Empty-rule exceptions
Each rule may match nothing only while the production code gives it nothing to check (for example, no class in `domain` yet). The test computes this on every run, so the exception ends by itself with the first class, method or field the rule applies to; nothing has to be removed by hand.

`scripts/verify.sh` allows zero unit tests only while the `@SpringBootApplication` class is the only production class; that exception also ends by itself with the first other production class.
