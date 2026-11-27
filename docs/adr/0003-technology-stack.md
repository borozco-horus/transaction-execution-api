# ADR 0003: Technology stack and versions

Status: Accepted (2026-11-26)

## Context
Policy: latest stable GA version that is compatible; Java is the latest LTS. No SNAPSHOT, milestone, RC, beta or preview. Versions managed by Spring Boot are kept unless an exception is documented here.
Sources consulted on 2026-11-26 (Maven Central metadata read at 2026-11-27T01:31Z). "Documented" means an official source states the compatibility. "Tested" means it ran in this repository. Nothing is tested yet.

## Decision

| Component | Version | Managed by Boot | Source |
|---|---|---|---|
| Java (LTS) | 25 | n/a | openjdk.org/projects/jdk/25 ("JDK 25 will be a long-term support (LTS) release", GA 2025-09-16) |
| Spring Boot | 4.2.0 | n/a | Maven Central (release 4.2.0, 2026-11-19); spring.io/projects/spring-boot; GitHub release v4.2.0 "Latest" |
| Maven | 3.10.2 | n/a | maven.apache.org/download.cgi ("latest release ... recommended for all users") |
| Maven Wrapper | 3.3.4, type `only-script` | no | Maven Central; maven.apache.org/tools/wrapper |
| PostgreSQL server | 19.0 (image `postgres:19.0`) | n/a | postgresql.org (19.0 released 2026-11-19); Docker Hub official image tag `19.0` |
| PostgreSQL JDBC driver | 42.7.14 | yes | Boot 4.2.0 BOM; Maven Central |
| Flyway (`spring-boot-starter-flyway` + `flyway-database-postgresql`) | 12.11.0 | yes | Boot 4.2.0 BOM; Boot how-to "use `org.flywaydb:flyway-database-postgresql` with PostgreSQL" |
| Testcontainers (`testcontainers-postgresql`) | 2.0.5 | yes | Boot 4.2.0 BOM; Maven Central; GitHub release 2.0.5 "Latest" |
| JUnit Jupiter | 6.1.3 | yes | Boot 4.2.0 BOM |
| ArchUnit (`archunit-junit6`) | 1.5.1 | no | Maven Central; GitHub release 1.5.1; user guide (`archunit-junit6` for JUnit 6) |
| WireMock | 3.13.2 | no | Maven Central (4.0.0 is beta only); wiremock.org download page |
| Spotless Maven plugin | 3.12.0 | no | Maven Central; plugin-maven CHANGES (2026-11-21) |
| google-java-format (via Spotless) | 2.0.0 | no | GitHub release v2.0.0; Spotless 3.11.0 default |
| Compiler / Surefire / Failsafe plugins | 3.16.0 / 3.6.1 / 3.6.1 | yes | Boot 4.2.0 BOM |

No exceptions to Boot-managed versions.

PostgreSQL JDBC 42.7.15 (2026-11-23, security release) was evaluated against the official changelog (jdbc.postgresql.org/changelogs/2026-11-23-42.7.15-release/) and not adopted, because none of its fixes is needed by this service:
- JDBC `{...}` escapes, `preferQueryMode=simple`, `setBinaryStream`, `CopyManager`, fastpath, XML, GSS, `sslNegotiation=direct`, `pg_service.conf` and `BaseDataSource.setUrl()` fixes cover features this service does not use.
- The `BigDecimal` binary-format fix (CVE-2026-134847: scale or weight beyond 16 bits was truncated) is not reachable: amounts are rejected before persistence unless scale <= 2 and they fit `NUMERIC(19,2)` (spec A1, A2), and provider balances are validated the same way (spec D6).
- The `ssl` value, `server_version` parsing and SASL fixes concern a malicious server or network attacker under `sslmode=prefer`. They are relevant if the database connection crosses an untrusted network, which is out of scope here.
Revisit when Boot manages 42.7.15 or later, or if the connection crosses an untrusted network.

Timing: Flyway, WireMock and JPA are added only in the phase that uses them. The skeleton phase uses Boot, the JDBC driver, Testcontainers, ArchUnit and Spotless.

## Compatibility

| Pair | Documented | Tested |
|---|---|---|
| Boot 4.2.0 + Java 25 | Yes: "requires at least Java 17 and is compatible with versions up to and including Java 27" | No |
| Boot 4.2.0 + Maven 3.10.2 | Yes: Maven "3.6.3 or later" | No |
| Spotless 3.12.0 + Maven/Java | Yes: Maven >= 3.1.0, JRE 17+; `spotless:check` bound to `verify` | No |
| google-java-format 2.0.0 + Java 25 syntax | Partly: Java 25 support since 1.34.0; 2.0.0 replaces the layout engine | No |
| ArchUnit 1.5.1 + Java 25 / JUnit 6 | Yes: class file 69 supported since 1.4.1; `archunit-junit6` | No |
| Testcontainers 2.0.5 + local Docker 29.9.2 | Not found. 2.0.2 sets default Docker API 1.44 | No (group 1) |
| Flyway 12.11.0 + PostgreSQL 19 | Not found (driver reference page 404; release notes do not mention 19) | No (group 1: temporary migration applied and validated, then removed) |
| pgJDBC 42.7.14 + PostgreSQL 19 | Not found ("supports eleven server versions", no list) | No (group 1 connection test) |
| WireMock 3.13.2 + Boot 4.2 / Jetty 12.1 | Not found | No (provider phase) |
| Spring Initializr + Boot 4.2.0 + Java 25 | Summary of start.spring.io metadata, raw JSON not checked | No (group 1) |

## Local environment (checked 2026-11-26)
- JDK: OpenJDK 25.0.5.1 (`java` and `javac` in `/usr/lib/jvm/java-25-openjdk-amd64`), installed by the owner on 2026-11-26.
- Docker 29.9.2, Docker Compose v5.6.1.
- No system Maven; the wrapper provides it.

## Maven distribution checksum
`distributionSha256Sum` in `.mvn/wrapper/maven-wrapper.properties` (documented property). Apache publishes SHA-512 and a PGP signature, not SHA-256 (Central has `.sha512` and `.asc`, `.sha256` returns 404). Procedure: download `apache-maven-3.10.2-bin.zip`, verify it against the official `.sha512` from downloads.apache.org and Maven Central, then compute its SHA-256. The SHA-256 is derived locally, not published.

## Risks
- Spring Boot 4.2.0 and PostgreSQL 19.0 are one week old: first releases of their lines.
- No official source states Flyway, pgJDBC or Testcontainers support for PostgreSQL 19 or Docker 29. Group 1 tests the JDBC connection through Testcontainers and a temporary Flyway migration; the result is recorded here.
- google-java-format 2.0.0 is a new major version with a new layout engine. There is no existing code to reformat.
- palantir-java-format 2.103.0 is on Maven Central, but its GitHub releases page shows 2.102.0 as latest. That is one reason it was not chosen.
- The WireMock Spring Boot integration has no documented Boot 4 support. WireMock is used without it unless that is verified.

## Alternatives
- Spring Boot 4.1.3 (stable patch line): more mature; fallback only if 4.2.0 fails and the owner approves after seeing the evidence.
- PostgreSQL 18.7: more mature, with the same lack of documented Flyway/pgJDBC statements; fallback only if 19.0 fails and the owner approves after seeing the evidence.
- Flyway 13.13.0: newest, but overrides Boot without a present reason.
- Maven 4.0.0-rc-7: excluded (RC; "NOT safe for production use").
- WireMock 4.0.0-beta.44: excluded (beta).
- Java 21 (previous LTS): rejected by policy.
- palantir-java-format 2.103.0: GitHub release missing (see Risks).

## Consequences
- Boot-managed versions stay unchanged.
- Group 1 must test: JDK 25 build, Initializr output, the Docker 29 + Testcontainers + PostgreSQL 19 connection, and Flyway 12.11.0 applying and validating a temporary migration on PostgreSQL 19.
- If PostgreSQL 19.0 or Boot 4.2.0 fails, work stops and the evidence goes to the owner before any fallback.
- CI uses its own JDK 25 (group 4).
