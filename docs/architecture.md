# Architecture

Single deployable Spring Boot service on Java 25 with one PostgreSQL database. No CQRS, Kafka, Kubernetes or microservices.

## Layers

Base package and groupId are `transactions`; no reverse-domain prefix because the project has no domain to derive one from.

| Layer | Contains | May depend on |
|---|---|---|
| `domain` | Transaction model, status, type, `accountId` rules (D13), amount scale and normalization (A1), money rules (R5 to R7) | Java standard library only |
| `application` | Use cases (execute, query), ports `TransactionRepository` and `TransactionProvider` | `domain` |
| `infrastructure` | `infrastructure.persistence` (JDBC repository adapter with explicit SQL), `infrastructure.provider` (HTTP client adapter with its concurrency limit and circuit breaker, spec D14), configuration | `application`, `domain` |
| `api` | REST controllers, request/response DTOs, error mapping to ProblemDetail, request id filter (D18) | `application`, `domain` |

Dependency direction: `api` -> `application` -> `domain`, `infrastructure` -> `application` -> `domain`. Nothing depends on `api` or `infrastructure` except the Spring Boot main class in the base package.

- `domain` does not depend on Spring, JDBC or HTTP.
- `application` does not depend on `api` or `infrastructure` and does not use `@Transactional`. Each repository port operation runs in its own short transaction inside the adapter.
- Ports exist only for the provider and the repository. Other collaborators are concrete classes.
- SQL and row mapping stay in `infrastructure.persistence`. There are no persistence entities: rows map directly to domain types (ADR 0003, Persistence access).

## Execute flow (ADR 0001, ADR 0002)
1. `api` maps the request and validates the shape (400).
2. `domain` rejects an amount with more than 2 decimals after stripping trailing zeros, normalizes it to scale 2 without rounding, then applies business rules (spec D3 order). `api` translates `INVALID_AMOUNT_SCALE` to 400 and the R5 to R7 violations to 422.
3. `application` inserts the PENDING row, with idempotency key and request hash when present, in one atomic insert. On a key unique violation only, it reads the existing row and compares hashes; that request does not call the provider, unless the stored transaction is `FAILED` and this request wins the conditional update that puts it back to `PENDING` (spec D20).
4. The request that inserted the row, or that won the re-attempt, calls `TransactionProvider` outside any database transaction. The adapter does not follow redirects and never repeats a request that may have been sent. Before sending, it checks its concurrency limit and its circuit breaker; a call rejected by either returns `NotReached` without a request (spec D14). An attempt that failed before any byte left (connection refused, DNS failure, connect timeout) is tried again at most twice, within a time bound (spec D19).
5. `application` stores the final status with an update conditional on the row still being PENDING. If no row matches, it re-reads the row and responds from the persisted status (spec D10).

## Query flow
`GET /transactions` goes through `application` to a paged repository query (offset, `limit + 1` rows, no count), ordered by `created_at desc, id desc` and backed by the indexes in spec D11. `page` × `limit` is capped at 10,000 (spec D16). `GET /transactions/{id}` reads one row by primary key (spec D12).

## Verification
`src/test/java/transactions/ArchitectureTest.java` (ArchUnit, production classes only) enforces the layer dependencies above, no `@Transactional` in `application`, `java.sql` and `org.springframework.jdbc` used only in `infrastructure.persistence`, Tomcat and Catalina classes used only by `api.ApiExceptionHandler`, `java.sql.SQLException` also allowed in `api.ApiExceptionHandler` and nowhere else outside persistence (it reads the SQLState for the error log, spec D18), and no `double`/`float`/`Double`/`Float` fields. `productionClassesResideInKnownLayers` requires every production class other than the main class to be in `domain`, `application`, `infrastructure` or `api`, so a misspelled package (in code or in a rule) fails as soon as a class exists. The Spring Boot main class is excluded explicitly from the "nothing depends on api or infrastructure" rule. "Ports only for provider and repository" is enforced by review only. The match between the Flyway schema and the adapter's SQL is tested by integration tests against real PostgreSQL (Testcontainers).

### Test layers
- Unit tests cover the domain rules, the use cases (with an in-memory repository and a recording provider), the request hash, query parameter parsing and the OpenAPI document (`OpenApiDocumentTest` checks it against the code).
- ArchUnit tests enforce the layer rules above.
- Integration tests cover HTTP end to end against real PostgreSQL and WireMock. They include provider timeouts, dropped connections and redirects, ten concurrent requests with one idempotency key, and a database that is down.

`scripts/verify.sh` runs the Spotless check, the unit and architecture tests (Surefire) and the integration tests (Failsafe). Docker is required: the integration tests start PostgreSQL 18.7 with Testcontainers and the provider with an in-process WireMock. It fails if any test is skipped or if a required suite runs zero tests. CI runs it on every pull request and on pushes to `main`. On pull requests CI also runs the compose smoke test on x86-64 and arm64 ([operations](operations.md#tested-environments-and-resource-limits)) and `scripts/check-migrations.sh`, which fails if a migration that already exists on `main` was changed.

### Empty-rule exceptions
Each rule may match nothing only while the production code gives it nothing to check (for example, no class in `domain` yet). The test computes this on every run, so the exception ends by itself with the first class, method or field the rule applies to; nothing has to be removed by hand.

`scripts/verify.sh` allows zero unit tests only while the `@SpringBootApplication` class is the only production class; that exception also ends by itself with the first other production class.
