# Spring Boot 2, 3 and 4: what changed between the majors

Author: Animesh Kumar Dubey

Three versions of the same book-catalogue application (REST API, JPA on in-memory H2, Actuator), one
per Spring Boot major. The Boot 3 and 4 versions also call a remote pricing service. Each folder has unit,
integration and regression (golden-file) suites and needs no Docker or network for `make test`.

H2 stays the default. Each folder also has `application-postgresql.yml`, `application-mysql.yml`,
`application-oracle.yml` and `application-sqlserver.yml` profiles, a `databases` package that uses
Spring Data JPA next to JdbcTemplate (Boot 2) or JdbcClient and JdbcTemplate (Boot 3 and 4) on one
table, and `make test-db DB=<db>` to run the same tests on that database (see each folder's
"Databases" section).

| Folder | Spring Boot | Spring Framework | Java | Notable stack | Tests (unit / integration / regression) |
|---|---|---|---|---|---|
| [`spring-boot-2`](spring-boot-2/README.md) | 2.7.18 | 5.3 | 11 | `javax.*`, Hibernate 5, Tomcat 9, Jackson 2 | 42 / 40 / 14 |
| [`spring-boot-3`](spring-boot-3/README.md) | 3.5.16 | 6.2 | 21 | `jakarta.*`, Hibernate 6.6, Tomcat 10.1, Micrometer | 43 / 45 / 19 |
| [`spring-boot-4`](spring-boot-4/README.md) | 4.2.0 | 7.1 | 21 | Jakarta EE 11, Hibernate 7, Tomcat 11, Jackson 3, JUnit 6 | 26 / 51 / 20 |

Run any of them with its own JDK, for example
`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 make -C spring-boot-4 test`.

## 2.x: starters and auto-configuration

Boot 2 is the classic shape: starters, auto-configuration, `@ConfigurationProperties`, profiles,
Actuator and test slices with `@MockBean`. 2.7 added the `AutoConfiguration.imports` file and
`@AutoConfiguration`, which Boot 3 requires, so 2.7 is the stepping stone.

## 2 to 3: Jakarta, Java 17 and observability

| Area | Boot 2.7 | Boot 3.x |
|---|---|---|
| Java baseline | 8 | 17 (virtual threads with `spring.threads.virtual.enabled` on 21, 3.2) |
| Namespace | `javax.*` | `jakarta.*` (Hibernate 6, Tomcat 10, Validation 3) |
| Errors | `ErrorAttributes` / own `ApiError` JSON | RFC 9457 `ProblemDetail` (`spring.mvc.problemdetails.enabled`) |
| HTTP clients | `RestTemplate`, `WebClient` | `@HttpExchange` interfaces, `RestClient` (3.2) |
| Data access | `JdbcTemplate`, JPA | also `JdbcClient` (3.2) |
| Observability | Spring Cloud Sleuth | Micrometer Observation and Tracing |
| Operations | | structured logging (3.4), SSL bundles (3.1), graceful shutdown by default (3.4), AOT / native images |
| Configuration properties | `@ConstructorBinding` needed | constructor binding implied for a single constructor |
| Testing | `@MockBean` | `@MockitoBean` and `MockMvcTester` (3.4 with Framework 6.2) |

Upgrade steps are in `spring-boot-3/README.md`.

## 3 to 4: modules, Jackson 3 and Framework 7

| Area | Boot 3.5 | Boot 4.x |
|---|---|---|
| Packaging | one big `spring-boot-autoconfigure` | one module per technology, with `spring-boot-starter-webmvc`, `-restclient`, `-webmvc-test`, ... |
| JSON | Jackson 2, `@JsonComponent`, `spring.jackson.parser.*` | Jackson 3, `@JacksonComponent`, `JsonMapperBuilderCustomizer`, `spring.jackson.json.read/write.*` |
| API versions | hand-made | `spring.mvc.apiversion.*` + `@GetMapping(version = ...)` |
| HTTP clients | hand-made `HttpServiceProxyFactory` beans | `@ImportHttpServices` groups configured by `spring.http.serviceclient.<group>.*` |
| Retries | Spring Retry | `@Retryable` and `@EnableResilientMethods` in Spring core |
| Null-safety | Spring's own annotations | JSpecify |
| Configuration properties | absent `Optional` could bind as `null` | absent `Optional` binds to `Optional.empty()` (4.1) |
| Actuator | health API in the actuator module | `spring-boot-health` module; liveness/readiness probes on by default |
| Testing | `@MockBean` deprecated, `TestRestTemplate` with `@SpringBootTest` | `@MockBean` removed, `RestTestClient` via `@AutoConfigureRestTestClient`, JUnit 6 |
| Deprecations | | `RestTemplate` support deprecated (4.2) |

Upgrade steps are in `spring-boot-4/README.md`.

## Without Spring Boot

The underlying Framework features (5.3, 6.2, 7.1) are shown without Boot in `../spring-mvc`. Features of
Spring 7 that need no Boot support (`BeanRegistrar`, `@ConcurrencyLimit`, the HTTP `QUERY` method) are
covered there and not repeated in `spring-boot-4`.
