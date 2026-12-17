# Spring MVC 5, 6 and 7: what changed between the majors

Author: Animesh Kumar Dubey

Three versions of the same book-catalogue REST API, written with plain Spring Framework Web MVC (no
Spring Boot). Each one boots as a classic WAR through a `WebApplicationInitializer`, starts an embedded
Tomcat only in tests, and has unit, integration and regression (golden-file) suites.

| Folder | Spring Framework | Java | Servlet / Tomcat | JSON | Tests (unit / integration / regression) |
|---|---|---|---|---|---|
| [`spring-mvc-5`](spring-mvc-5/README.md) | 5.3.39 | 8 | `javax.servlet` 4 / Tomcat 9 | Jackson 2 | 45 / 49 / 22 |
| [`spring-mvc-6`](spring-mvc-6/README.md) | 6.2.19 | 17 | `jakarta.servlet` 6.0 / Tomcat 10.1 | Jackson 2 | 44 / 46 / 25 |
| [`spring-mvc-7`](spring-mvc-7/README.md) | 7.1.1 | 21 | `jakarta.servlet` 6.1 / Tomcat 11 | Jackson 3 | 51 / 59 / 28 |

Run any of them with its own JDK, for example
`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make -C spring-mvc-7 test`.

Each version also stores books in H2, PostgreSQL, MySQL, Oracle or SQL Server through
JdbcTemplate or JPA/Hibernate wired by hand (profiles `jdbc` and `jpa`; in memory stays the
default). `make test-db DB=<db>` runs them on a real database; see the Databases section of each
README.

## 5.x: the Java 8 baseline

Spring 5.0 raised the baseline to Java 8 and Servlet 3.1, and the 5.x line added what most Web MVC
code still uses: `ResponseStatusException`, functional endpoints (`RouterFunction`, 5.2),
`allowedOriginPatterns` for CORS and the opt-in `PathPatternParser` (5.3). Errors are each
application's own JSON shape, written in a `@RestControllerAdvice`. Clients are `RestTemplate`.

## 5 to 6: Jakarta EE and standard errors

| Area | Spring 5.3 | Spring 6.x |
|---|---|---|
| Java baseline | 8 | 17 (records, text blocks, sealed types) |
| Namespace | `javax.servlet`, `javax.validation` | `jakarta.servlet`, `jakarta.validation` (Servlet 5+, Tomcat 10+) |
| Error responses | your own JSON in `@ExceptionHandler` | RFC 9457 `ProblemDetail`, `ErrorResponseException`, `ResponseEntityExceptionHandler` |
| Validation | `@Valid` on bodies only | also built-in method validation of `@PathVariable` / `@RequestParam` (6.1) |
| Path matching | `AntPathMatcher` by default, trailing slash matches | `PathPatternParser` by default, no trailing-slash match |
| HTTP clients | `RestTemplate` | `@HttpExchange` interfaces (6.0), `RestClient` (6.1) |
| Observability | none built in | Micrometer `ServerHttpObservationFilter` |
| Testing | MockMvc, `@MockBean` (Boot) | `MockMvcTester`, `@MockitoBean` (6.2) |

Upgrade steps are in `spring-mvc-6/README.md` ("Upgrading from the previous major").

## 6 to 7: versioning, client groups, Jackson 3 and null-safety

| Area | Spring 6.2 | Spring 7.x |
|---|---|---|
| Java baseline | 17 | 17 (this tutorial uses 21) |
| Jakarta EE | 10 (Servlet 6.0) | 11 (Servlet 6.1, Tomcat 11) |
| API versions | hand-made (`/v1/` paths, custom conditions) | `@GetMapping(version = ...)`, `configureApiVersioning`, deprecation and sunset headers |
| HTTP clients | one `HttpServiceProxyFactory` per interface | `@ImportHttpServices` groups, `RestClientHttpServiceGroupConfigurer`, client-side versions |
| JSON | Jackson 2 (`com.fasterxml.jackson`) | Jackson 3 (`tools.jackson`, immutable `JsonMapper`, unchecked exceptions); properties of plain classes sorted alphabetically by default |
| Null-safety | `org.springframework.lang.Nullable` | JSpecify `@NullMarked` / `@Nullable` |
| Resilience | Spring Retry (separate project) | `@Retryable`, `@ConcurrencyLimit`, `RetryTemplate` in core |
| Bean registration | `BeanDefinitionRegistryPostProcessor` | `BeanRegistrar` |
| HTTP methods | GET, POST, ... | also `QUERY` (7.1) |
| Problem details | `instance` filled in from the request path | `instance` left empty (7.1); optional rendering of unhandled exceptions |
| Testing | MockMvc, `WebTestClient` for servers | `RestTestClient` for controllers, contexts and servers; JsonUnit assertions (7.1) |

Upgrade steps are in `spring-mvc-7/README.md` ("Upgrading 6.2 to 7.x").

## With Spring Boot

The same features as Spring Boot applications, with the configuration done through properties, are in
`../spring-boot` (Boot 2.7 runs on Spring 5.3, Boot 3.5 on 6.2, Boot 4.2 on 7.1).
