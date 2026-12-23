---
paths:
  - "**/*.java"
---

# Java rules

- Inject dependencies through the constructor only. No `@Autowired` on fields or setters.
- Represent money as `java.math.BigDecimal`. Never `double`, `float` or `long` cents mixed with BigDecimal. Compare amounts with `compareTo`, not `equals`.
- Classes in a `domain` package import nothing from `org.springframework`, `java.sql`, `jakarta.servlet` or any HTTP client library.
- Classes in an `application` package import nothing from `api` or `infrastructure` packages.
- A method annotated `@Transactional`, or anything it calls, never invokes the provider client or any other remote call.
- SQL and JDBC types live in infrastructure.persistence. Exception: api.error.ErrorLogDescription may read SQLException.getSQLState() for logging (D18), enforced by a narrow ArchUnit rule.
- The provider HTTP client takes connect and response timeouts from configuration and has every automatic retry disabled.
- Do not catch an exception only to log it and continue, unless the use case defines a response for the failure (ADR 0001, final save).
