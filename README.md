# transaction-execution-api

REST API that executes CREDIT/DEBIT transactions against an external provider and stores the result. Work in progress: `POST /transactions` and `GET /transactions` are implemented; run instructions and design notes are not complete yet.

Requirements and design decisions live in [`docs/`](docs/).

## Requirements

- JDK 25
- Docker (PostgreSQL for local runs and Testcontainers for tests)

Maven is provided by the wrapper (`./mvnw`).

## Local database

```sh
cp .env.example .env
docker compose up -d
```

## Checks

```sh
./scripts/verify.sh       # format check, unit, architecture and integration tests
./mvnw spotless:apply     # fix formatting
```

CI runs the same script on every pull request and on pushes to `main`.

## Workflow

GitHub Flow: branch off `main`, open a pull request, merge when CI is green.
No release or develop branches.
