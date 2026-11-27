# Architecture

Single deployable Spring Boot service with one PostgreSQL database. No CQRS, Kafka, Kubernetes or microservices.

## Layers (packages under the base package, name PENDING)

| Layer | Contains | May depend on |
|---|---|---|
| `domain` | Transaction model, status, type, money rules (R5 to R7) | Java standard library only |
| `application` | Use cases (execute, query), ports `TransactionRepository` and `TransactionProvider` | `domain` |
| `infrastructure` | `infrastructure.persistence` (JPA entities, repository adapter), `infrastructure.provider` (HTTP client adapter), configuration | `application`, `domain` |
| `api` | REST controllers, request/response DTOs, error mapping to ProblemDetail | `application`, `domain` |

Dependency direction: `api` -> `application` -> `domain`, `infrastructure` -> `application` -> `domain`. Nothing depends on `api` or `infrastructure` except Spring wiring.

- `domain` does not depend on Spring, JPA or HTTP.
- `application` does not depend on `api` or `infrastructure`. It may use Spring transaction annotations only if the owner approves; otherwise boundaries are managed by the adapter. PENDING.
- Ports exist only for the provider and the repository. Other collaborators are concrete classes.
- JPA entities stay in `infrastructure.persistence`. The api never exposes them.

## Execute flow (ADR 0001)
1. `api` maps the request and validates the shape (400).
2. `domain` applies business rules (422).
3. `application` saves PENDING in its own committed transaction.
4. `application` calls `TransactionProvider` outside any database transaction.
5. `application` saves the final status in a new short transaction.

## Query flow
`GET /transactions` goes through `application` to a paged repository query, using indexed filters and the `created_at desc, id desc` order.

## Verification
Architecture rules are enforced by review only. An automated check (e.g. ArchUnit) is PENDING and needs dependency approval.
