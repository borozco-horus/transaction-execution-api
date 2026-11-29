# ADR 0003: Technology stack and versions

Status: Accepted (2026-11-26)

## Context
Policy: latest stable GA version that is compatible; Java is the latest LTS. No SNAPSHOT, milestone, RC, beta or preview. Versions managed by Spring Boot are kept unless an exception is documented here.
Sources consulted on 2026-11-26 (Maven Central metadata read at 2026-11-27T01:31Z). "Documented" means an official source states the compatibility. "Tested" means it ran in this repository.

## Decision

| Component | Version | Managed by Boot | Source |
|---|---|---|---|
| Java (LTS) | 25 | n/a | openjdk.org/projects/jdk/25 ("JDK 25 will be a long-term support (LTS) release", GA 2025-09-16) |
| Spring Boot | 4.2.0 | n/a | Maven Central (release 4.2.0, 2026-11-19); spring.io/projects/spring-boot; GitHub release v4.2.0 "Latest" |
| Maven | 3.10.2 | n/a | maven.apache.org/download.cgi ("latest release ... recommended for all users") |
| Maven Wrapper | 3.3.4, type `only-script` | no | Maven Central; maven.apache.org/tools/wrapper |
| PostgreSQL server | 18.7 (image `postgres:18.7`) | n/a | postgresql.org (18.7 released 2026-11-12, supported until 2030-11-14); image tag pulled and run in group 1 |
| PostgreSQL JDBC driver | 42.7.14 | yes | Boot 4.2.0 BOM; Maven Central |
| Spring JDBC (`JdbcClient`, via `spring-boot-starter-jdbc`) | Spring Framework 7.1.0 | yes | Boot 4.2.0 BOM (`spring-framework.version`) |
| Flyway (`spring-boot-starter-flyway` + `flyway-database-postgresql`) | 12.11.0 | yes | Boot 4.2.0 BOM; Boot how-to "use `org.flywaydb:flyway-database-postgresql` with PostgreSQL" |
| Testcontainers (`testcontainers-postgresql`) | 2.0.5 | yes | Boot 4.2.0 BOM; Maven Central; GitHub release 2.0.5 "Latest" |
| JUnit Jupiter | 6.1.3 | yes | Boot 4.2.0 BOM |
| ArchUnit (`archunit-junit6`) | 1.5.1 | no | Maven Central; GitHub release 1.5.1; user guide (`archunit-junit6` for JUnit 6) |
| Spring MVC and `RestClient` (`spring-boot-starter-webmvc`) | Spring Framework 7.1.0, Tomcat 11.0.27, Jackson 3.1.8 | yes | Boot 4.2.0 BOM; `dependency:tree` on 2026-11-28 |
| WireMock (`org.wiremock:wiremock-standalone`, test scope) | 3.13.2 | no | Maven Central (4.0.0 is beta only); wiremock.org download page |
| Resilience4j (`io.github.resilience4j:resilience4j-circuitbreaker`, core module, no Spring starter) | 2.4.0 | no | Maven Central metadata read on 2026-11-29 (`release` 2.4.0, published 2026-03-14); approved by the owner on 2026-11-29 |
| Spring Boot Actuator (`spring-boot-starter-actuator`) | 4.2.0 | yes | Boot 4.2.0 BOM; approved by the owner on 2026-11-29 |
| Spotless Maven plugin | 3.12.0 | no | Maven Central; plugin-maven CHANGES (2026-11-21) |
| google-java-format (via Spotless) | 2.0.0 | no | GitHub release v2.0.0; Spotless 3.11.0 default |
| Compiler / Surefire / Failsafe plugins | 3.16.0 / 3.6.1 / 3.6.1 | yes | Boot 4.2.0 BOM |
| Build image | `eclipse-temurin:25-jdk-noble@sha256:4ddc1a8bdaf283421df5487411aff10b797ccf1e06a339041005114c8f489b5c` | n/a | Docker Hub official image; digest of the multi-platform index read with `docker buildx imagetools inspect` on 2026-11-28 |
| Runtime image | `eclipse-temurin:25-jre-noble@sha256:f3dd0838e69b881cc382237d5901e74ae3705b1056ad964b2e0e523b174fef99` (OpenJDK 25.0.5.1 LTS) | n/a | Same source and date |
| PostgreSQL image (compose) | `postgres:18.7@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328` | n/a | Same source and date; same 18.7 tag as Testcontainers |
| WireMock image (base of `wiremock/Dockerfile`, compose provider mock) | `wiremock/wiremock:3.13.2@sha256:0d4ecb3e4dc8213fd7a4d37d6a78f6e6b553a6d2e15bd51b0999781282ac61b3` | n/a | Same source and date; same version as the test library |
| Swagger UI image (compose `swagger-ui`, demo only) | `swaggerapi/swagger-ui:v5.36.0@sha256:a6c9dae9b7bf7aa691ad8cf76574d0a9c3c8ce6e0d3946d6bb55acc36f24c4e5` | n/a | Docker Hub tag list read on 2026-11-29 (v5.36.0 latest release, pushed 2026-11-23); index digest read with `docker buildx imagetools inspect` (amd64 and arm64 included). Added 2026-11-29 at the owner's request |

No exceptions to Boot-managed versions.

PostgreSQL 18.7 instead of the latest GA 19.0: an exception to the latest-GA policy, approved by the owner on 2026-11-26. Reason: Flyway 12.11.0 (Boot-managed) warned on 19.0 that "The latest verified version of PostgreSQL is 18". 19.0 passed the same tests; the change is not due to a test failure. Revisit when the Boot-managed Flyway is verified with PostgreSQL 19.

PostgreSQL JDBC 42.7.15 (2026-11-23, security release) was evaluated against the official changelog (jdbc.postgresql.org/changelogs/2026-11-23-42.7.15-release/) and not adopted, because none of its fixes is needed by this service:
- JDBC `{...}` escapes, `preferQueryMode=simple`, `setBinaryStream`, `CopyManager`, fastpath, XML, GSS, `sslNegotiation=direct`, `pg_service.conf` and `BaseDataSource.setUrl()` fixes cover features this service does not use.
- The `BigDecimal` binary-format fix (CVE-2026-134847: scale or weight beyond 16 bits was truncated) is not reachable: amounts are rejected before persistence unless scale <= 2 and they fit `NUMERIC(19,2)` (spec A1, A2), and provider balances are validated the same way (spec D6).
- The `ssl` value, `server_version` parsing and SASL fixes concern a malicious server or network attacker under `sslmode=prefer`. They are relevant if the database connection crosses an untrusted network, which is out of scope here.
Revisit when Boot manages 42.7.15 or later, or if the connection crosses an untrusted network.

Timing: Flyway and WireMock are added only in the phase that uses them. JPA is not used (see Persistence access). The skeleton phase uses Boot, the JDBC driver, Testcontainers, ArchUnit and Spotless.

## Compatibility

| Pair | Documented | Tested |
|---|---|---|
| Boot 4.2.0 + Java 25 | Yes: "requires at least Java 17 and is compatible with versions up to and including Java 27" | Yes (group 1: build and context start on JDK 25.0.5.1) |
| Boot 4.2.0 + Maven 3.10.2 | Yes: Maven "3.6.3 or later" | Yes (group 1, through the wrapper) |
| Spotless 3.12.0 + Maven/Java | Yes: Maven >= 3.1.0, JRE 17+; `spotless:check` bound to `verify` | No |
| google-java-format 2.0.0 + Java 25 syntax | Partly: Java 25 support since 1.34.0; 2.0.0 replaces the layout engine | No |
| ArchUnit 1.5.1 + Java 25 / JUnit 6 | Yes: class file 69 supported since 1.4.1; `archunit-junit6` | No |
| Testcontainers 2.0.5 + local Docker 29.9.2 | Not found. 2.0.2 sets default Docker API 1.44 | Yes (group 1: connected, server API 1.56) |
| Flyway 12.11.0 + PostgreSQL 18.7 | Flyway's own log names 18 as "the latest verified version" (no documentation page found; driver reference page 404) | Yes (group 1: migration applied and validated, no version warning) |
| Flyway 12.11.0 + PostgreSQL 19.0 | Not found; Flyway logs that 19.0 is newer than verified | Yes, with that warning (group 1); not used |
| pgJDBC 42.7.14 + PostgreSQL 18.7 | Not found ("supports eleven server versions", no list) | Yes (group 1: `SHOW server_version` = 18.7) |
| WireMock 3.13.2 (standalone) + Boot 4.2.0 classpath | Not found | Yes: `HttpTransactionProviderIT` starts WireMock, serves a stub and verifies the request on JDK 25 with the Boot 4.2.0 test classpath. WireMock runs as a plain server, not inside a Spring context |
| Spring Initializr + Boot 4.2.0 + Java 25 | Yes: start.spring.io metadata lists bootVersion 4.2.0 and javaVersion 25 | Yes (group 1: project generated with them) |

## Local environment (checked 2026-11-26)
- JDK: OpenJDK 25.0.5.1 (`java` and `javac` in `/usr/lib/jvm/java-25-openjdk-amd64`), installed by the owner on 2026-11-26.
- Docker 29.9.2, Docker Compose v5.6.1.
- No system Maven; the wrapper provides it.

## Group 1 results (2026-11-26)
- `pom.xml`, `mvnw`, `mvnw.cmd`, `.gitattributes` and `.mvn/wrapper/maven-wrapper.properties` generated by start.spring.io (Boot 4.2.0, Java 25, dependencies `jdbc`, `postgresql`, `testcontainers`). Wrapper 3.3.4, `only-script`, Maven 3.10.2, as generated.
- Initializr's `testcontainers-junit-jupiter` dependency was removed: the build compiles and the tests pass without it, and it is not pulled transitively.
- First run on PostgreSQL 19.0: `PostgresConnectionIT` passed, and a temporary Flyway probe applied and validated one migration (state SUCCESS) but logged "Using PostgreSQL 19.0 which is newer than the version Flyway has been verified with. The latest verified version of PostgreSQL is 18." The owner then approved PostgreSQL 18.7.
- On PostgreSQL 18.7: `PostgresConnectionIT` connects to `postgres:18.7` through Testcontainers 2.0.5 on Docker 29.9.2. The compose service reaches `healthy` and reports `18.7 (Debian 18.7-1.pgdg13+5)`. The temporary Flyway probe (`spring-boot-starter-flyway` + `flyway-database-postgresql`, one migration with `NUMERIC(19, 2)` and `TIMESTAMPTZ`) applied and validated with no version warning, then was removed.
- With Flyway on the classpath, Maven logged `Could not transfer metadata /.meta/prefixes.txt` with HTTP 401 for two repositories declared in `flyway-parent-12.11.0.pom`: `flyway-community-db-support` (maven.pkg.github.com) and `MavenFeed` (red-gate.pkgs.visualstudio.com). The build succeeded. Re-check in the persistence phase.
- `ddl-auto` and `open-in-view` do not apply: JPA is not used (see Persistence access).

## Persistence access (2026-11-28)
Decision: Spring JDBC (`JdbcClient`) with explicit SQL and Flyway migrations. No JPA or Hibernate. Approved by the owner on 2026-11-28.
- The two writes that carry the correctness of the flow are single SQL statements: the atomic PENDING insert with the idempotency key (ADR 0002) and the final `UPDATE ... WHERE status = 'PENDING'` whose row count tells the use case whether it applied (spec D10). With explicit SQL both are visible in the adapter.
- There is no entity/domain mapping: rows map directly to the domain `Transaction`.
- Without Hibernate there is no `ddl-auto=validate`. The match between the Flyway schema and the adapter's SQL is tested by integration tests against real PostgreSQL 18.7 (Testcontainers).
- Flyway verification: `spring-boot-dependencies` 4.2.0 manages `flyway.version` 12.11.0 (local BOM read on 2026-11-28). Flyway 12.11.0 with PostgreSQL 18.7 was tested in group 1 (see Compatibility). Re-checked when Flyway was added to `pom.xml` (2026-11-28): V1 applies on PostgreSQL 18.7 with no version warning; the two HTTP 401 metadata warnings from `flyway-parent` remain and the build succeeds. The Flyway artifacts in the local repository were resolved from Maven Central (`_remote.repositories`).

## Provider HTTP client (2026-11-28)
Decision: Spring `RestClient` over `JdkClientHttpRequestFactory` (the JDK `java.net.http.HttpClient`), built in `infrastructure.provider`. Provider tests use `org.wiremock:wiremock-standalone`. Approved by the owner on 2026-11-28.
- `spring-boot-starter-webmvc` is needed for `POST /transactions` anyway and brings `spring-web` (`RestClient`) and Jackson 3. `spring-boot-starter-restclient` is not added: the client is built by hand, so no Boot auto-configuration is used for it.
- The JDK client takes a connect timeout and a response (read) timeout from configuration and is built with `HttpClient.Redirect.NEVER` (spec D9). That it sends the POST only once and follows no redirect is proven by WireMock tests, not assumed.
- `wiremock-standalone` instead of `org.wiremock:wiremock`: the latter depends on Jetty 11.0.26 (its 3.13.2 POM), while the Boot 4.2.0 BOM manages Jetty 12.1.15 and would override it. The standalone artifact shades its Jetty, and `dependency:tree` shows no `org.eclipse.jetty` artifact on the classpath.
- The WireMock Spring Boot integration is not used (see Risks).

## Provider protection and health (2026-11-29)
- Circuit breaker: Spring Framework 7.1.0 has no circuit breaker. Its `org.springframework.resilience` package (read in the 7.1.0 jar) has only `@Retryable` and `@ConcurrencyLimit`. `resilience4j-circuitbreaker` 2.4.0 is used as a plain library inside the provider adapter: its POM depends only on `resilience4j-core` and `slf4j-api` (runtime; Boot manages SLF4J). No Resilience4j Spring Boot starter, annotations or AOP.
- Concurrency limit: a `java.util.concurrent.Semaphore` with `tryAcquire()` inside the adapter. Spring's `@ConcurrencyLimit(policy = REJECT)` does the same through an AOP proxy and throws `InvocationRejectedException`; the adapter is built by hand, has to turn a rejection into `NotReached` and has to order the limit before the breaker, so the annotation would add a proxy and an exception translation around three lines of JDK code.
- Health: `spring-boot-starter-actuator`, with only `health` exposed (spec D17).

## Container images (2026-11-28)
- Images are pinned by tag and index digest, so a re-pushed tag cannot change a build. Updating an image means updating its digest here and in `Dockerfile` or `compose.yaml`.
- The JDK image has no `unzip`. Without it `mvnw` downloads the `.tar.gz` distribution, which fails the zip's `distributionSha256Sum`, so the build stage installs `unzip` from the Ubuntu archive (unpinned package, build stage only; it is not in the runtime image).
- The runtime image runs as a dedicated system user `app`. The WireMock image runs as root by default; `wiremock/Dockerfile` copies the mappings into it with mode 0444 and runs it as `65534:65534`. Amended 2026-11-28: the mappings were first bind-mounted read-only, but a clone made with umask 027 left them unreadable to that user, and WireMock started healthy with no stubs.
- The Swagger UI image runs nginx with non-root workers. Compose builds it with an inline Dockerfile that creates `/spec` with mode 0755 and copies `docs/openapi.yaml` into it with mode 0444, for the same reason: a bind-mounted spec with mode 0640 answered 403 (tested 2026-11-29). The directory is created first because `COPY --chmod` also gives a directory it creates mode 0444, which answered 403 as well.

## Maven distribution checksum
`distributionSha256Sum` in `.mvn/wrapper/maven-wrapper.properties` (documented property). Apache publishes SHA-512 and a PGP signature, not SHA-256 (Central has `.sha512` and `.asc`, `.sha256` returns 404). Procedure: download `apache-maven-3.10.2-bin.zip`, verify it against the official `.sha512` from downloads.apache.org and Maven Central, then compute its SHA-256. The SHA-256 is derived locally, not published.
Done in group 1: both SHA-512 values matched; the PGP signature is good for key `88BE34F94BDB2B5357044E2E3A387D43964143E3`, listed in `downloads.apache.org/maven/KEYS` (not certified in a local web of trust). SHA-256 `7d69999d218e025cf1c14691ba748a09706e47999bd505009403cef9d757c2df`. A wrong value makes `mvnw` exit 1 ("Failed to validate Maven distribution SHA-256"); the correct value exits 0.

## Risks
- Spring Boot 4.2.0 is one week old: the first release of its line.
- No official documentation states Flyway, pgJDBC or Testcontainers support for PostgreSQL 18 or Docker 29. Support rests on the group 1 tests and on Flyway's own log message.
- google-java-format 2.0.0 is a new major version with a new layout engine. There is no existing code to reformat.
- palantir-java-format 2.103.0 is on Maven Central, but its GitHub releases page shows 2.102.0 as latest. That is one reason it was not chosen.
- The WireMock Spring Boot integration has no documented Boot 4 support. WireMock is used without it unless that is verified.

## Alternatives
- Spring Boot 4.1.3 (stable patch line): more mature; fallback only if 4.2.0 fails and the owner approves after seeing the evidence.
- PostgreSQL 19.0 (latest GA): passed the group 1 tests, but Flyway 12.11.0 reports it as newer than verified. Not used for now.
- Flyway 13.13.0: newest, but overrides Boot without a present reason.
- Maven 4.0.0-rc-7: excluded (RC; "NOT safe for production use").
- WireMock 4.0.0-beta.44: excluded (beta).
- Java 21 (previous LTS): rejected by policy.
- palantir-java-format 2.103.0: GitHub release missing (see Risks).

## Consequences
- Boot-managed versions stay unchanged.
- Group 1 tested the JDK 25 build, the Initializr output, the Docker 29 + Testcontainers + PostgreSQL connection, and a temporary Flyway migration (see Group 1 results).
- If Boot 4.2.0 fails, work stops and the evidence goes to the owner before any fallback.
- CI uses its own JDK 25 (group 4).
