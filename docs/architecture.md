# Architecture

Single deployable Spring Boot service on Java 25 with one PostgreSQL database. No CQRS, Kafka, Kubernetes or microservices.

## Layers

Base package and groupId are `transactions`; no reverse-domain prefix because the project has no domain to derive one from.

| Layer | Contains | May depend on |
|---|---|---|
| `domain` | Transaction model, status, type, money rules (R5 to R7) | Java standard library only |
| `application` | Use cases (execute, query), ports `TransactionRepository` and `TransactionProvider` | `domain` |
| `infrastructure` | `infrastructure.persistence` (JPA entities, repository adapter), `infrastructure.provider` (HTTP client adapter), configuration | `application`, `domain` |
| `api` | REST controllers, request/response DTOs, error mapping to ProblemDetail | `application`, `domain` |

Dependency direction: `api` -> `application` -> `domain`, `infrastructure` -> `application` -> `domain`. Nothing depends on `api` or `infrastructure` except the Spring Boot main class in the base package.

- `domain` does not depend on Spring, JPA or HTTP.
- `application` does not depend on `api` or `infrastructure` and does not use `@Transactional`. Each repository port operation runs in its own short transaction inside the adapter.
- Ports exist only for the provider and the repository. Other collaborators are concrete classes.
- JPA entities stay in `infrastructure.persistence`. The api never exposes them.

## Execute flow (ADR 0001, ADR 0002)
1. `api` maps the request and validates the shape (400).
2. `domain` applies business rules (422).
3. `application` inserts the PENDING row, with idempotency key and request hash when present, in one atomic insert. On a key unique violation only, it reads the existing row and compares hashes; that request never calls the provider.
4. The request that inserted the row calls `TransactionProvider` outside any database transaction. The adapter has no automatic retries and does not follow redirects.
5. `application` stores the final status with an update conditional on the row still being PENDING. If no row matches, it re-reads the row and responds from the persisted status (spec D10).

## Query flow
`GET /transactions` goes through `application` to a paged repository query (offset, `limit + 1` rows, no count), ordered by `created_at desc, id desc` and backed by the indexes in spec D11.

## Verification
Architecture rules are enforced by review until automated tests exist (ADR 0003, pending). When they are added, the Spring Boot main class is excluded explicitly from the "nothing depends on api or infrastructure" rule.
