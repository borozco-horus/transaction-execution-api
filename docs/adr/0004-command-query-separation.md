# ADR 0004: Command/query separation in code

Status: Accepted (2026-12-07)

## Context
The spec listed CQRS as a non-goal and the first version had one repository port, one query use case class and one controller for reads and writes. The owner asked for clearer, repeatable structure: commands and queries kept apart, one naming pattern per role, and rules that check it. The write path (idempotent insert, provider call, conditional final save) and the read path (paged filter, lookup by id) already share nothing but the `transactions` table and the domain model.

## Decision
- Commands and queries are separated in code only. One PostgreSQL table, one schema, one transaction per repository statement, as before. There is no separate read model, no events and no eventual consistency: a read sees every committed write.
- `application.command` holds `ExecuteTransactionCommand`, `ExecuteTransactionHandler` and the ports it uses: `TransactionCommandRepository` and `TransactionProvider`.
- `application.query` holds `ListTransactionsQuery`, `GetTransactionByIdQuery`, their handlers and the `TransactionQueryRepository` port.
- The two sides do not depend on each other. Both depend on `domain`.
- Each side has its own adapter (`JdbcTransactionCommandRepository`, `JdbcTransactionQueryRepository`) and its own controller (`TransactionCommandController`, `TransactionQueryController`). The adapters share the column list and the row mapping.
- The command side keeps a `findById` of its own: after a missed final update or a lost re-attempt it re-reads the row (spec D10, D20). This is part of the command flow, not a query.
- Naming: `<Verb><Noun>Command` and `<Get|List><Noun>Query` are records; each has a `<same name>Handler` with one public method, `handle`. `ArchitectureTest` enforces these rules, the separation of the two sides and the adapter, controller and configuration names.
- No generic `CommandHandler<C, R>` interface or dispatcher: there is one handler per use case and no code that would call them generically.

## Alternatives considered
- Keep one port and one use case class per direction of the API: fewer types, but reads and writes keep growing in the same classes.
- Full CQRS with a projection table or a read replica: needs a migration, a sync mechanism and a consistency story the challenge does not ask for (R14 is met by the indexes in spec D11).

## Consequences
- More types (two ports, two adapters, two controllers, three handlers), each with one reason to change.
- The HTTP API, the database schema and the configuration keys do not change.
- Logger names changed with the class names (`transactions.application.command.ExecuteTransactionHandler`, `transactions.api.error.ApiExceptionHandler`). Log filters that use the old names need updating.
