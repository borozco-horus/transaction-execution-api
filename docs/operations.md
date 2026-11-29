# Operations

How the Docker Compose stack and the local run are set up, what they were tested on, and what to do when start-up fails. The short version is in the [README](../README.md#quickstart).

## Compose services

Requires Docker with Compose v2. `docker compose up -d --build --wait` starts four services, with every port bound to `127.0.0.1`. It needs no `.env`: every variable in [`compose.yaml`](../compose.yaml) has a default equal to its value in [`.env.example`](../.env.example). A `.env` is only for overrides, for example `APP_PORT=18080`:

| Service | Host port | What it is |
|---|---|---|
| `app` | `APP_PORT` (8080) | This API, built by the multi-stage [`Dockerfile`](../Dockerfile). It runs as a non-root user, and its base images are pinned by digest. Configuration comes from the environment only. |
| `postgres` | `POSTGRES_PORT` (5432) | PostgreSQL 18.7. Flyway applies the migrations when the app starts. |
| `provider` | `PROVIDER_PORT` (8089) | WireMock 3.13.2 serving `POST /provider/v1/execute`. The image is built by [`wiremock/Dockerfile`](../wiremock/Dockerfile), which copies in [`wiremock/mappings`](../wiremock/mappings), so `--build` picks up changed stubs. |
| `swagger-ui` | `SWAGGER_PORT` (8081) | Swagger UI 5.36.0 for [`openapi.yaml`](openapi.yaml), at http://localhost:8081. Compose copies the spec into the image, so `--build` picks up a changed spec. Its server URL is `http://localhost:{port}` with `port` 8080; change the port in the UI when `APP_PORT` is overridden. Compose sets the app's `CORS_ALLOWED_ORIGINS` to `http://localhost:${SWAGGER_PORT}`, so open it as `localhost`, not `127.0.0.1` (another origin). |

Each service has a healthcheck, and `--wait` returns only when all four are healthy. The app's healthcheck calls `GET /actuator/health`, which includes the database check. The provider is healthy only once at least one stub is loaded, so a mock without stubs stops `up` instead of turning every transaction into `UNKNOWN`.

Stop with `docker compose down`, or `docker compose down -v` to also delete the database volume.

## Local run (app on the JVM)

Requires JDK 25. The app itself has no defaults for the database or the provider, so the local run needs the variables from `.env.example`. Start the database and the provider mock with Compose, then run the app with them:

```sh
cp .env.example .env
docker compose up -d --wait postgres provider
set -a && . ./.env && set +a
./mvnw spring-boot:run
```

| Variable | Meaning |
|---|---|
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | JDBC connection |
| `PROVIDER_BASE_URL` | Provider base URL. It is required, and the app does not start without a valid absolute http(s) URL. |
| `CORS_ALLOWED_ORIGINS` | Optional. Comma-separated exact origins allowed to call the API from a browser (spec D22). Empty by default: no CORS. Compose sets it to the Swagger UI origin. |
| `TRANSACTIONS_PROVIDER_CONNECT_TIMEOUT`, `TRANSACTIONS_PROVIDER_RESPONSE_TIMEOUT` | Optional. Defaults are `2s` and `5s` (spec A6). |
| `DB_STATEMENT_TIMEOUT`, `DB_SOCKET_TIMEOUT_SECONDS` | Optional database timeouts (spec D15). Defaults `2s` and `10`. The statement timeout is a duration in whole seconds that cancels a repository statement (500 on `GET`), and does not apply to Flyway. The socket timeout is in whole seconds, bounds a read on a connection that stopped answering, and applies to every connection, Flyway's included: a migration statement that runs longer than it fails start-up, so raise it for that deploy. |
| `TRANSACTIONS_PROVIDER_MAX_CONCURRENT_CALLS` | Optional. Provider calls in flight; one more is rejected at once as `PROVIDER_NOT_REACHED`. Default `50`, at least 1 (spec D14). |
| `TRANSACTIONS_PROVIDER_CIRCUITBREAKER_SLIDINGWINDOWSIZE`, `..._MINIMUMCALLS`, `..._FAILURERATETHRESHOLD`, `..._OPENDURATION`, `..._HALFOPENCALLS` | Optional circuit breaker (spec D14). Defaults `20`, `10`, `50` (percent), `10s`, `3`. Invalid values stop start-up. |

## Troubleshooting

- **Overrides.** Compose reads `.env` from the project directory when it exists, and a variable set in the shell wins over it. A key that is present but empty in `.env` (`APP_PORT=`) also falls back to the default, because the defaults use `${VAR:-value}`.
- **Port conflicts.** If a host port is taken, `up` fails with `Bind for 127.0.0.1:8080 failed: port is already allocated`. Set free ports in `.env`, for example `APP_PORT=18080` and `PROVIDER_PORT=18089`, run `docker compose up -d --wait` again and use those ports in the curl commands. In Swagger UI, set the `port` server variable to the new `APP_PORT`; with another `SWAGGER_PORT`, compose allows the matching origin. For the local run, also change the port in `DB_URL` when you change `POSTGRES_PORT`, and in `PROVIDER_BASE_URL` when you change `PROVIDER_PORT`.

## Tested environments and resource limits

Tested on 2026-11-28 on Linux amd64 with Docker 29.9.2 and Compose v5.6.1:
- Five cold starts in a row (`down -v`, then `up -d --build --wait`), each healthy in about 11 s and answering 201.
- A cold start with the app limited to 1 CPU and 768 MB: the JVM saw both limits and its heap ceiling was 576 MiB (`-XX:MaxRAMPercentage=75`). Spring started in 3.0 s and used 156 MiB after 50 requests.
- With 0.5 CPU, Spring started in 6.1 s.
- `docker compose build --no-cache` from a fresh clone, on an empty BuildKit builder.
- A checkout with `core.autocrlf=true`.
- A clone made with `umask 027`.
- `docker compose restart app`, and stopping and starting `postgres` while the app runs (503 while it is down, then 2xx with no manual step).

On every pull request, CI runs `docker compose up -d --build --wait` from the checkout, without a `.env`, on `ubuntu-latest` (x86-64) and `ubuntu-24.04-arm` (arm64). It then checks a 201 `EXECUTED`, a 201 `REJECTED` and a 200 query. No macOS or Windows host was tested.

## Further limits

The main limits are in the [README](../README.md#known-limits). These are the remaining ones:
- The pool waits at most 2 s for a connection. With the database down, a request answers 503 within about 2 s. When the pool is exhausted, a request also fails after 2 s: with 503 before the PENDING insert, or with 202 PENDING if the final save gets no connection (spec D10). The pool size is Hikari's default and is not tuned.
- The image build skips tests, because they run in `verify.sh`. The CI smoke test checks three requests, not the full [demo](demo.md) sequence.
- An undecodable query string is mapped to 400 through a Tomcat exception type. Changing the servlet container would turn it back into a 500.
- The idempotency key scope is global, so a 409 deliberately reveals nothing about the other request.
- With CORS on, a request from an origin that is not listed (for example Swagger UI opened as `127.0.0.1:8081`) gets Spring's 403 with the plain-text body `Invalid CORS request`, not a problem with a `code`. It is not in `openapi.yaml`; the browser hides it from the page anyway.
