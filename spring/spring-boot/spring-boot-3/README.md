# Spring Boot 3.5: Jakarta, ProblemDetail, RestClient, observability and virtual threads

Author: Animesh Kumar Dubey

The book catalogue from `../spring-boot-2`, rebuilt on the Boot 3 line to show what 3.0 to 3.5 added.
Each feature is a package under `src/main/java/com/tutorials/springboot3/` with tests in `tests/`.

| | Version |
|---|---|
| Spring Boot | 3.5.16 (latest 3.5 patch) |
| Spring Framework | 6.2.19 (managed by Boot) |
| Hibernate / Jackson / Micrometer | 6.6.53 / 2.21 / 1.15 |
| Tomcat | 10.1 (`jakarta.servlet`) |
| Java | 21 (`.java-version`); Boot 3 needs Java 17+, virtual threads need 21 |

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Java 17 baseline, `jakarta.*` namespace, records as DTOs and `@ConfigurationProperties` | 3.0 | `catalog`, `config` | `ConfigurationAndThreadsTest`, `BehaviourPinsTest` |
| RFC 9457 `ProblemDetail`, `ErrorResponseException`, `ResponseEntityExceptionHandler` | 3.0 | `problem`, `catalog` | `BookControllerStandaloneTest`, `BookControllerWebMvcTest`, golden `problem-*.json` |
| Declarative HTTP interface clients (`@HttpExchange`) | 3.0 | `httpclient` | `PricingServiceTest`, `PricingIntegrationTest` |
| `RestClient` fluent client, `ClientHttpRequestFactoryBuilder` | 3.2 / 3.4 | `httpclient` | `PricingServiceTest`, `CatalogApiIntegrationTest` |
| `JdbcClient` | 3.2 | `jdbcclient` | `PersistenceIntegrationTest`, golden `report-authors.json` |
| Micrometer Observation API | 3.0 | `observability` | `BookServiceTest`, `ObservabilityIntegrationTest` |
| Virtual threads (`spring.threads.virtual.enabled`) | 3.2 | `virtualthreads` | `VirtualThreadsIntegrationTest`, `ConfigurationAndThreadsTest` |
| AOT / GraalVM native runtime hints | 3.0 | `aot` | `RuntimeHintsTest` |
| Structured logging (ECS, GELF, Logstash, custom formatter) | 3.4 | `logging` | `CatalogLogFormatterTest`, `LoggingAndLifecycleIntegrationTest` |
| SSL bundles (PEM/JKS, `server.ssl.bundle`, client settings) | 3.1 | `ssl` | `SslBundleIntegrationTest`, `ActuatorInfoIntegrationTest` |
| Graceful shutdown (default since 3.4), `SmartLifecycle` phases | 2.3 / 3.4 | `lifecycle` | `LoggingAndLifecycleIntegrationTest` |
| `@ConditionalOnBooleanProperty` | 3.5 | `catalog.CatalogSeeder` | golden tests (seeded data) |
| Testing: `@MockitoBean`, `MockMvcTester` | 3.4 (Framework 6.2) | `tests/` | `BookControllerWebMvcTest`, `BookControllerStandaloneTest` |
| Docker Compose support, Testcontainers `@ServiceConnection` | 3.1 | README only | not used: they need Docker |

Tests: 33 unit, 23 integration, 18 regression (74, counting parameterised cases).

## The demo app

```
GET    /api/books[?author=]        books sorted by title
GET    /api/books/{id}             one book, or a 404 problem document
GET    /api/books/{id}/price       the book + a quote from the pricing service (HTTP interface client)
POST   /api/books                  201 + Location; 400 / 409 problems
DELETE /api/books/{id}             204 or 404 problem
GET    /api/reports/authors        JdbcClient report
GET    /api/runtime/threads        which threads served the request and an @Async task
GET    /api/about                  bound configuration + a classpath resource
GET    /actuator/{health,info,metrics}
```

## Jakarta EE and records

**What.** Every `javax.persistence`, `javax.validation` and `javax.servlet` import became `jakarta.*`.
DTOs and configuration became records:

```java
public record BookRequest(
        @NotBlank @Pattern(regexp = "[0-9\\- ]{13,17}", message = "must be an ISBN-13") String isbn,
        @NotBlank @Size(max = 200) String title, ...) { }

@ConfigurationProperties("catalog")
@Validated
public record CatalogProperties(@DefaultValue("City Library") @NotBlank String name,
                                @DefaultValue @Valid Pricing pricing, ...) {
    public record Pricing(@DefaultValue("http://localhost:8080/fake-pricing") URI baseUrl,
                          @DefaultValue("2s") Duration timeout, ...) { }
}
```

**Why.** Java EE moved to the Eclipse Foundation, which could not keep the `javax` name. Records make
immutable DTOs and settings one-liners; Boot 3 binds them through the constructor without `@ConstructorBinding`.

**Common mistakes.** Mixing old `javax.*` libraries into a Boot 3 app (they compile but are never
picked up); keeping `@ConstructorBinding` at type level (removed); JPA entities as records (JPA needs a
no-arg constructor and mutability).

## ProblemDetail errors (`problem`, `catalog`)

**What.** Errors are RFC 9457 documents (`application/problem+json`): `type`, `title`, `status`,
`detail`, `instance` plus extension members.

```java
public class BookNotFoundException extends ErrorResponseException {
    public BookNotFoundException(long id) {
        super(HttpStatus.NOT_FOUND, problem(id), null);   // the exception carries its response
    }
}

@RestControllerAdvice
public class CatalogProblemHandler extends ResponseEntityExceptionHandler {
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(...) {
        ProblemDetail problem = ex.getBody();
        problem.setProperty("errors", sortedFieldErrors);
        ...
    }
}
```

**Why.** A standard error shape clients can rely on, instead of each app's own `ApiError` (compare
Boot 2). `ResponseEntityExceptionHandler` covers Spring MVC's own exceptions too (405, 415, unknown URL),
see the golden `problem-*.json` files.

**When to use.** Every new HTTP API. Use stable `type` URIs that clients can switch on.

**Common mistakes.** Setting `spring.mvc.problemdetails.enabled` and also writing your own
`ResponseEntityExceptionHandler` subclass (Boot's backs off, which is fine, but know which one runs);
putting stack traces or exception messages from libraries into `detail`.

## HTTP interface clients and RestClient (`httpclient`)

**What.** `PriceClient` is only an interface; `HttpServiceProxyFactory` turns it into an HTTP client on
top of a `RestClient`. `PricingService.quoteFluent` writes the same call with the fluent API.

```java
@HttpExchange(url = "/prices", accept = "application/json")
public interface PriceClient {
    @GetExchange("/{isbn}")
    PriceQuote quote(@PathVariable String isbn);
}

@Bean
PriceClient priceClient(RestClient pricingRestClient) {
    return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(pricingRestClient)).build()
            .createClient(PriceClient.class);
}
```

**Why.** `RestClient` (3.2) is the modern synchronous client (`RestTemplate` is in maintenance mode).
HTTP interfaces remove request-building boilerplate, like Feign without an extra dependency.

**When to use.** Interfaces for a remote API with several endpoints; the fluent `RestClient` for
one-off calls or custom status handling.

**Common mistakes.** `RestClient.create()` instead of the injected `RestClient.Builder` (you lose Boot's
Jackson settings, observations and customizers); forgetting that 4xx/5xx throw by default; no timeouts
(set them with `ClientHttpRequestFactorySettings`, 3.4). Boot 4 can create all of this from properties
(`@ImportHttpServices`), see `../spring-boot-4`.

## JdbcClient (`jdbcclient`)

```java
jdbc.sql("""
        select author, count(*) as titles, sum(copies) as copies
        from books group by author having count(*) >= :minTitles
        order by copies desc, author
        """)
    .param("minTitles", minTitles)
    .query(AuthorStats.class)      // columns mapped onto the record by name
    .list();
```

**Why.** A fluent, named-parameter API over `JdbcTemplate` for read models and reports where SQL is
clearer than JPA. **Common mistake:** mixing it with JPA in one transaction without `flush()`; Hibernate
may not have written pending changes yet (see `PersistenceIntegrationTest`).

## Observability (`observability`)

**What.** `CatalogObservations.lookup` wraps each book lookup in `Observation.createNotStarted("catalog.book.lookup", registry).observe(...)`.
Boot's handlers turn it into a timer (`/actuator/metrics/catalog.book.lookup`), a span when Micrometer
Tracing is present, and correlated logs.

**Why.** Instrument once, get metrics and traces. Boot 3 also observes every HTTP request
(`http.server.requests`), `RestClient` call and JDBC query (with extra modules).

**Common mistakes.** Putting ids or user input in *low*-cardinality key values: each distinct value is a
new time series. Ids belong in high-cardinality values, which only reach traces
(`BehaviourPinsTest.metricsNeverCarryTheHighCardinalityBookId`). Test with `TestObservationRegistry`.

## Virtual threads (`virtualthreads`)

```yaml
spring.threads.virtual.enabled: true   # Tomcat, @Async, @Scheduled, Kafka/Rabbit listeners...
```

`GET /api/runtime/threads` returns `{"request":{"virtual":true,"threadName":"tomcat-handler-2"},"async":{"virtual":true,...}}`.

**Why.** Blocking code scales like reactive code for I/O-bound workloads, without changing the programming model.
**Common mistakes.** Expecting CPU-bound work to get faster (it doesn't); long `synchronized` blocks around I/O
(they pin the carrier thread on Java 21; Java 24 fixed most pinning); thread-pool-size tuning that no
longer applies; `ThreadLocal`-heavy caches (millions of threads, millions of copies).

## AOT and native images (`aot`)

**What.** `CatalogRuntimeHints` declares a classpath resource and reflective access; `@ImportRuntimeHints`
attaches it to the bean that needs it. `RuntimeHintsPredicates` verify the hints in a plain unit test.

**Why.** GraalVM native images start in milliseconds and use less memory, but only include what was
declared at build time. Spring's AOT engine generates most hints; you add the rest.

**Run.** `mvn -Pnative native:compile` (needs GraalVM 21+ installed; not part of `make test`) or
`mvn spring-boot:process-aot` to see the generated sources. **Common mistakes:** loading resources or
classes by computed names without hints; `@Profile`/`@ConditionalOn...` decisions are frozen at build time.

## Structured logging (`logging`)

```yaml
logging.structured.format.console: ecs     # or gelf, logstash, or a class name:
logging.structured.format.console: com.tutorials.springboot3.logging.CatalogLogFormatter
```

`CatalogLogFormatter implements StructuredLogFormatter<ILoggingEvent>` writes one JSON object per line
with Boot's `JsonWriter`, including SLF4J 2 key/value pairs (`log.atInfo().addKeyValue("phase", 0)`).
The demo profile uses it. **Common mistake:** parsing human-readable logs with regexes in the log pipeline.

## SSL bundles (`ssl`)

```yaml
spring.ssl.bundle.pem:
  catalog-server.keystore: { certificate: classpath:ssl/catalog-server.crt, private-key: classpath:ssl/catalog-server.key }
  catalog-client.truststore.certificate: classpath:ssl/catalog-server.crt
server.ssl.bundle: catalog-server     # used by SslBundleIntegrationTest
```

The client side: `ClientHttpRequestFactorySettings.ofSslBundle(bundles.getBundle("catalog-client"))`.
`SslBundleIntegrationTest` runs real HTTPS on localhost. The key pair in `src/main/resources/ssl` is a
**test-only** self-signed certificate (see `ssl/README.txt`). **Common mistakes:** converting PEM to JKS
by hand (not needed any more); committing real private keys; trusting everything in test clients instead of
trusting the one test certificate.

## Graceful shutdown and lifecycle (`lifecycle`)

`server.shutdown=graceful` (default since 3.4) lets in-flight requests finish, up to
`spring.lifecycle.timeout-per-shutdown-phase`. `ShutdownAuditor` is a `SmartLifecycle` in phase 0, so it
stops after the web server has drained. **Common mistake:** doing cleanup in `@PreDestroy` of beans that
requests still use.

## Docker Compose and Testcontainers (described, not used)

`spring-boot-docker-compose` (3.1) starts the services of a `compose.yaml` when the app starts and
creates the connection details automatically; `@ServiceConnection` (3.1) does the same for Testcontainers
in tests. Both need a Docker daemon, which this repository's tests avoid, so they are not part of the
build. With Docker available you would add the dependency and a `compose.yaml` with, for example, PostgreSQL.

## Testing in Boot 3

* `@MockitoBean` / `@MockitoSpyBean` (Framework 6.2) replace `@MockBean` / `@SpyBean`.
* `MockMvcTester` (6.2): AssertJ-style MockMvc, auto-configured by `@WebMvcTest` / `@AutoConfigureMockMvc`.
* `MockRestServiceServer.bindTo(RestClient.Builder)` for client unit tests.
* `@DynamicPropertySource` to point the app at a server started by the test (`support.FakePricingServer`).
* `TestObservationRegistry` for observations, `RuntimeHintsPredicates` for AOT hints, `OutputCaptureExtension` for logs.

## How to run

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test            # unit + integration + regression
make test-unit       # also test-integration, test-regression
make golden          # rewrite tests/regression/golden/*.json, then review the diff
make run             # demo profile: seeded data, fake pricing service, JSON logs, http://localhost:8080
curl localhost:8080/api/books/1/price
curl localhost:8080/api/runtime/threads
```

## Upgrading from the previous major (Boot 2.7 to 3.x)

1. Upgrade to 2.7 first and fix its deprecations; move auto-configurations to the `AutoConfiguration.imports` file.
2. Java 17+.
3. `javax.*` to `jakarta.*` (persistence, validation, servlet, annotation, transaction). Libraries must
   have Jakarta versions (Hibernate 6, Tomcat 10, Jetty 11+).
4. `@ConstructorBinding` is no longer needed on types (moved to `...context.properties.bind` for constructors).
5. Trailing-slash matching is off (`/api/books/` no longer matches `/api/books`).
6. Hibernate 6: changed ID generation defaults and HQL/JPQL parser; check queries.
7. Actuator: `/actuator/httptrace` became `httpexchanges`; tracing moved from Spring Cloud Sleuth to Micrometer Tracing.
8. Spring Security 6: `WebSecurityConfigurerAdapter` is gone, use `SecurityFilterChain` beans.
9. Use `spring-boot-properties-migrator` at runtime to find renamed properties.

Going further: `../spring-boot-4/README.md` (modular starters, Jackson 3, API versioning, `@ImportHttpServices`).
