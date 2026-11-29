# Operations

How the Docker Compose stack and the local run are set up, what they were tested on, and what to do when start-up fails. The short version is in the [README](../README.md#quickstart).

## Compose services

Requires Docker with Compose v2. `docker compose up -d --build --wait` starts three services, with every port bound to `127.0.0.1` (host ports are set in `.env`):

| Service | Host port | What it is |
|---|---|---|
| `app` | `APP_PORT` (8080) | This API, built by the multi-stage [`Dockerfile`](../Dockerfile). It runs as a non-root user, and its base images are pinned by digest. Configuration comes from the environment only. |
| `postgres` | `POSTGRES_PORT` (5432) | PostgreSQL 18.7. Flyway applies the migrations when the app starts. |
| `provider` | `PROVIDER_PORT` (8089) | WireMock 3.13.2 serving `POST /provider/v1/execute`. The image is built by [`wiremock/Dockerfile`](../wiremock/Dockerfile), which copies in [`wiremock/mappings`](../wiremock/mappings), so `--build` picks up changed stubs. |

Each service has a healthcheck, and `--wait` returns only when all three are healthy. The app's healthcheck calls `GET /transactions?limit=1`, so it also checks the database. The provider is healthy only once at least one stub is loaded, so a mock without stubs stops `up` instead of turning every transaction into `UNKNOWN`.

Stop with `docker compose down`, or `docker compose down -v` to also delete the database volume.

## Local run (app on the JVM)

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

## Troubleshooting

- **Missing configuration.** `docker compose` stops before creating any container if `.env` is missing or a key is empty, and it names the key (`required variable APP_PORT is missing a value`).
- **Port conflicts.** If a host port is taken, `up` fails with `Bind for 127.0.0.1:8080 failed: port is already allocated`. Pick free ports in `.env`, for example `APP_PORT=18080` and `PROVIDER_PORT=18089`, run `docker compose up -d --wait` again and use those ports in the curl commands. For the local run, also change the port in `DB_URL` when you change `POSTGRES_PORT`, and in `PROVIDER_BASE_URL` when you change `PROVIDER_PORT`.

## Tested environments and resource limits

Tested on 2026-11-28 on Linux amd64 with Docker 29.9.2 and Compose v5.6.1:
- Five cold starts in a row (`down -v`, then `up -d --build --wait`), each healthy in about 11 s and answering 201.
- A cold start with the app limited to 1 CPU and 768 MB: the JVM saw both limits and its heap ceiling was 576 MiB (`-XX:MaxRAMPercentage=75`). Spring started in 3.0 s and used 156 MiB after 50 requests.
- With 0.5 CPU, Spring started in 6.1 s.
- `docker compose build --no-cache` from a fresh clone, on an empty BuildKit builder.
- A checkout with `core.autocrlf=true`.
- A clone made with `umask 027`.
- `docker compose restart app`, and stopping and starting `postgres` while the app runs (503 while it is down, then 2xx with no manual step).

On every pull request, CI runs the same `cp .env.example .env` and `docker compose up -d --build --wait` on `ubuntu-latest` (x86-64) and `ubuntu-24.04-arm` (arm64). It then checks a 201 `EXECUTED`, a 201 `REJECTED` and a 200 query. No macOS or Windows host was tested.
