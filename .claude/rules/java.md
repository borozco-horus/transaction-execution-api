---
paths:
  - "**/*.java"
---

# Java rules

- Inject dependencies through the constructor only. No `@Autowired` on fields or setters.
- Represent money as `java.math.BigDecimal`. Never `double`, `float` or `long` cents mixed with BigDecimal. Compare amounts with `compareTo`, not `equals`.
- Classes in a `domain` package import nothing from `org.springframework`, `jakarta.persistence`, `jakarta.servlet` or any HTTP client library.
- Classes in an `application` package import nothing from `api` or `infrastructure` packages.
- A method annotated `@Transactional`, or anything it calls, never invokes the provider client or any other remote call.
- JPA `@Entity` classes never appear in controller signatures, request/response DTOs or `api` packages.
- The provider HTTP client takes connect and response timeouts from configuration and has every automatic retry disabled.
- Do not catch an exception only to log it and continue.
