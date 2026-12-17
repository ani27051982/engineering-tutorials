# Spring MVC 7: API versioning, HTTP service groups, Jackson 3 and resilience

Author: Animesh Kumar Dubey

The book-catalogue API of `../spring-mvc-5` and `../spring-mvc-6`, rebuilt with **plain Spring
Framework 7.1 Web MVC** (no Spring Boot) on Java 21. Each feature that Spring 7.0 or 7.1 added
lives in its own package with a runnable example and unit, integration and regression tests.

| | Version |
|---|---|
| Spring Framework | 7.1.1 (latest 7.x GA on Maven Central at the time of writing) |
| Spring Boot | not used: the app boots through a `WebApplicationInitializer` (classic WAR) |
| Java | 21 (`.java-version`); Spring 7 keeps the Java 17 baseline and recommends Java 25 |
| Servlet API / container | Servlet 6.1 (Jakarta EE 11); embedded Tomcat 11.0.27 for tests and `make run` only |
| JSON | Jackson 3.1.8 (`tools.jackson`) |
| Null safety | JSpecify 1.0.1 |
| Tests | JUnit 6.1.3, Mockito 5.24, AssertJ 3.27 (`MockMvcTester`), JsonUnit 5.1.1, `RestTestClient` |

Library versions are the ones Spring Boot 4.2.0 manages, with Spring Framework itself on the
newer 7.1.1 patch.

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| API versioning: `@GetMapping(version = ...)`, baseline versions `"1.0+"`, `configureApiVersioning`, deprecation/sunset headers | 7.0 | `versioning`, `bootstrap` | `VersionedControllerTest`, `BehaviourPinsTest`, golden `books-v1.json`, `books-v2.json`, `problem-unsupported-version.json` |
| HTTP service client groups: `@ImportHttpServices`, `RestClientHttpServiceGroupConfigurer`, `HttpServiceProxyRegistry`, `@HttpExchange(version = ...)` | 7.0 | `httpservice` | `HttpServiceGroupsIntegrationTest` |
| Jackson 3 by default: `tools.jackson`, immutable `JsonMapper`, `ValueSerializer`/`ValueDeserializer`, unchecked `JacksonException`, `HttpMessageConverters` builder | 7.0 | `jackson3`, `bootstrap` | `CatalogJsonTest`, `BehaviourPinsTest`, golden `stats.json` |
| JSpecify null safety: `@NullMarked` packages, `@Nullable` (also on generics) | 7.0 | every `package-info.java`, `nullsafety` | `TitlesTest`, `BookServiceTest` |
| Core resilience: `@Retryable`, `@ConcurrencyLimit`, `@EnableResilientMethods`, `RetryTemplate`/`RetryPolicy` | 7.0 | `resilience` | `ResilienceUnitTest`, `ResilienceIntegrationTest`, `ServletStackIntegrationTest`, `BehaviourPinsTest` |
| Programmatic bean registration: `BeanRegistrar` | 7.0 | `registrar` | `ExportersTest`, `WebContextIntegrationTest`, golden `books.csv`, `books.md` |
| `RestTestClient` (bind to controller, application context or live server) | 7.0 | tests | every test class except the pure unit ones |
| HTTP `QUERY` method (RFC 10008): `RequestMethod.QUERY`, `@HttpExchange(method = "QUERY")` | 7.1 | `query`, `httpservice` | `SearchQueryTest`, `ServletStackIntegrationTest`, golden `search-software-after-2000.json` |
| Problem details for unhandled exceptions: `ProblemDetailsConfigurer.renderUnhandledExceptions` | 7.1 | `problem`, `bootstrap` | `WebContextIntegrationTest`, golden `problem-unhandled.json` |
| `ProblemDetail.instance` no longer set automatically; request-aware `ErrorResponse.Interceptor` | 7.1 | `problem` | `ProblemHandlerTest`, `BehaviourPinsTest` |
| JsonUnit support in spring-test (`.json(...)` assertions) | 7.1 | tests | `VersionedControllerTest`, `ServletStackIntegrationTest` |

Test counts: 44 unit, 22 integration, 20 regression (86 in total).

## The demo application

```
GET   /api/books                 list; shape depends on the API-Version header (1.0 default, 2.0)
GET   /api/books/{id}            one book, 1.0 or 2.0 shape
GET   /api/books/count           baseline mapping "1.0+": same for every version
POST  /api/books                 2.0 only: create a book
QUERY /api/search                search with a JSON body (HTTP QUERY method)
GET   /api/books/{id}/stock      copies in stock, @Retryable against a flaky "warehouse"
POST  /api/ops/reindex           @ConcurrencyLimit(1, REJECT): a second concurrent call gets 503
GET   /api/ops/stats             statistics (server side of the "ops" client group)
GET   /api/export, /api/export/{csv|markdown}   exporters registered by a BeanRegistrar
GET   /api/ops/boom              a deliberate bug: generic 500 problem
```

Source layout (`src/main/java/com/tutorials/springmvc7/`): `bootstrap`, `catalog`,
`nullsafety`, `versioning`, `jackson3`, `httpservice`, `resilience`, `registrar`, `query`,
`problem`. Tests in `tests/unit`, `tests/integration`, `tests/regression` (+ `golden/`) and
`tests/support`.

## API versioning (`versioning`, Spring 7.0)

**What.** A request's API version is resolved once (here from the `API-Version` header) and
then takes part in request mapping, like the path or the HTTP method. One URL can have one
handler per version.

```java
@GetMapping(path = "/{id}", version = "1.0") public BookV1 getV1(@PathVariable long id) { ... }
@GetMapping(path = "/{id}", version = "2.0") public BookV2 getV2(@PathVariable long id) { ... }
@GetMapping(path = "/count", version = "1.0+") public Map<String, Integer> count() { ... } // baseline

@Override // WebConfig
public void configureApiVersioning(ApiVersionConfigurer configurer) {
    configurer.useRequestHeader("API-Version")
            .setDefaultVersion("1.0")                    // old clients send no header
            .setDeprecationHandler(ApiVersions.deprecationHandler()); // Deprecation/Sunset/Link headers
}
```

**Why.** Before Spring 7 you either put the version in the path (`/v1/books`, `/v2/books`,
duplicating every controller) or wrote custom `RequestCondition`s. Now resolution (header, query
parameter, path segment, media type parameter), parsing (`"2"` equals `"2.0"`), validation and
deprecation are built in, and the same `version` attribute exists on the client side
(`@HttpExchange`, `RestClient.apiVersion(...)`, `RestTestClient`).

**When to use.** Public APIs with clients you cannot upgrade in lockstep. Version only the
endpoints that change: unversioned mappings match every version, and baseline versions
(`"1.0+"`) carry unchanged endpoints forward.

**Common mistakes.**
* A version no mapping declares (`3.0`) is a **400** problem; a valid version with no matching
  handler for that method (POST with `1.0` here) is a **404** (`BehaviourPinsTest`).
* `setVersionRequired(true)` and a default version cannot be combined.
* Standalone MockMvc does not read `WebConfig`: pass the same strategy with
  `setApiVersionStrategy(...)` (see `ApiVersions.strategy()` and `tests/support/StandaloneSetup`).

## HTTP service client groups (`httpservice`, Spring 7.0)

**What.** `@ImportHttpServices` registers `@HttpExchange` interfaces as beans, in named groups.
Each group shares one `RestClient`; a `RestClientHttpServiceGroupConfigurer` configures them.

```java
@Configuration
@ImportHttpServices(group = "catalog", types = {CatalogClient.class, SearchClient.class})
@ImportHttpServices(group = "ops", types = OpsClient.class)
class HttpServicesConfig {
    @Bean
    RestClientHttpServiceGroupConfigurer configurer(Environment env) {
        return groups -> {
            groups.forEachClient((group, builder) -> builder.baseUrl(env.getRequiredProperty("catalog.base-url")));
            groups.filterByName("catalog").forEachClient((group, builder) ->
                    builder.apiVersionInserter(ApiVersionInserter.useHeader("API-Version")));
        };
    }
}

@HttpExchange("/api/books")
interface CatalogClient {
    @GetExchange(url = "/{id}", version = "2.0") BookV2 get(@PathVariable long id);
}
```

**Why.** In Spring 6 each interface needed its own `HttpServiceProxyFactory` and `@Bean` method.
Groups remove that boilerplate and make "all clients of service X share these settings" explicit.
Spring Boot 4 configures groups from `spring.http.serviceclient.<group>.*` properties.

**When to use.** Any application calling HTTP APIs it can describe as interfaces.

**Common mistakes.** `filterByName` narrows the *next* `forEach...` call only (the filter is reset
afterwards). The interfaces are proxies, so they are not found by component scanning; import them.

## Jackson 3 (`jackson3`, Spring 7.0)

**What.** Spring 7 uses Jackson 3 by default (`tools.jackson.*`; annotations stay in
`com.fasterxml.jackson.annotation`). `JsonMapper` is immutable and built with a builder;
serializers are `ValueSerializer`/`ValueDeserializer`; exceptions are unchecked.

```java
public static JsonMapper.Builder builder() {
    return JsonMapper.builder().addModule(new GenreJacksonModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
}

@Override // WebConfig: the 7.0 converter builder
public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
    builder.withJsonConverter(new JacksonJsonHttpMessageConverter(CatalogJson.builder()));
}
```

**Why.** Jackson 3 drops years of legacy defaults: java.time is built in, dates are ISO strings,
properties of plain classes are sorted alphabetically, and the API no longer forces `IOException`
handling. Jackson 2 support is deprecated in Spring 7.

**Common mistakes.**
* Passing a finished `JsonMapper` to `new JacksonJsonHttpMessageConverter(mapper)`: Spring's
  `ProblemDetail` mix-in is then missing and problems come out with a nested `properties` object
  and `null`s. Pass the **builder** (`BehaviourPinsTest.problemDetailsAreFlatWithoutNulls`).
* Forgetting map keys: `Map<Genre, Long>` keys need `addKeySerializer`/`addKeyDeserializer`.
* `Jackson2ObjectMapperBuilder` has no Jackson 3 successor; use `JsonMapper.builder()`.

## JSpecify null safety (`nullsafety`, every `package-info.java`)

**What.** `@NullMarked` on a package makes every type non-null unless marked `@Nullable`.
JSpecify can annotate type arguments (`List<@Nullable String>`), arrays and varargs.

```java
@NullMarked package com.tutorials.springmvc7.nullsafety;

public static @Nullable String firstNonBlank(List<@Nullable String> candidates) { ... }
public static String displayTitle(String title, @Nullable String subtitle) { ... }
```

**Why.** Spring 7 annotates its whole codebase with JSpecify (replacing
`org.springframework.lang.Nullable` and JSR 305). Tools such as NullAway or IntelliJ IDEA, and
Kotlin, then know exactly what can be null when calling Spring or your code.

**Common mistakes.** The annotations do nothing at runtime: keep `Objects.requireNonNull` at
trust boundaries (see the `Book` record). Prefer `Optional` for "maybe" return values and
`@Nullable` for fields and parameters.

## Resilience (`resilience`, Spring 7.0)

**What.** Retry and concurrency throttling moved into the core framework (no Spring Retry
dependency).

```java
@Retryable(includes = WarehouseUnavailableException.class,
        maxRetriesString = "${catalog.stock.max-retries:3}", delayString = "${catalog.stock.delay-ms:20}",
        multiplier = 2.0)
public StockLevel stockFor(long bookId) { ... }

@ConcurrencyLimit(limit = 1, policy = ConcurrencyLimit.ThrottlePolicy.REJECT)
public String reindex() { ... }

new RetryTemplate(RetryPolicy.builder().includes(X.class).maxRetries(3).delay(Duration.ofMillis(10)).build())
        .invoke(() -> warehouse.copiesInStock(id));   // programmatic variant
```

**Why.** Transient failures of remote systems are normal; a bounded retry with back-off hides
them from users. A concurrency limit (bulkhead) protects expensive operations.

**When to use.** Idempotent calls to remote systems; jobs that must not overlap.

**Common mistakes.** Forgetting `@EnableResilientMethods` (the annotations are then silently
ignored; `ResilienceIntegrationTest.stockServiceIsProxied`); calling the annotated method from
the same bean (no proxy); retrying non-transient errors (keep `includes` narrow: a 404 is never
retried here).

## BeanRegistrar (`registrar`, Spring 7.0)

**What.** A class implementing `BeanRegistrar` registers beans with code, deciding from the
`Environment` how many and which.

```java
public void register(BeanRegistry registry, Environment env) {
    registry.registerBean("csvExporter", CsvExporter.class);
    if (env.getProperty("catalog.export.markdown", Boolean.class, true)) {
        registry.registerBean("markdownExporter", MarkdownExporter.class,
                spec -> spec.supplier(ctx -> new MarkdownExporter("Book catalogue")));
    }
    registry.registerBean("exportService", ExportService.class, spec -> spec.supplier(ctx ->
            new ExportService(ctx.bean(BookService.class), ctx.beanProvider(BookExporter.class).orderedStream().toList())));
}
```

**Why.** A `@Bean` method always yields exactly one bean. Registrars handle loops and conditions
cleanly and are AOT/native friendly.

**Common mistakes.** A registrar runs only when imported with `@Import` (or registered on a
`GenericApplicationContext`); declaring it as a `@Bean`/`@Component` does not call `register`.
It gets no dependency injection: resolve beans inside the suppliers.

## HTTP QUERY (`query`, Spring 7.1)

**What.** `QUERY` (RFC 10008) is a safe, idempotent method that carries a request body.

```java
@RequestMapping(path = "/api/search", method = RequestMethod.QUERY, consumes = "application/json")
public SearchResult search(@RequestBody BookQuery query) { ... }
```

**Why.** Complex search criteria do not fit in a URL, but POST tells caches and proxies the
request may change state. QUERY keeps GET semantics with a body.

**Common mistakes.** There is no `@QueryMapping`/`@QueryExchange` shortcut yet. Pick a path no
`GET /{id}` template also matches, otherwise a GET returns a type-mismatch 400 instead of the
405 that tells clients to use QUERY.

## Problem details in 7.1 (`problem`)

**What.** `renderUnhandledExceptions(true)` turns exceptions no handler deals with into a generic
500 problem (message not exposed). Spring 7.1 also stopped filling `ProblemDetail.instance`; an
`ErrorResponse.Interceptor` (now with a request-aware method) restores it.

```java
public void configureProblemDetails(ProblemDetailsConfigurer c) { c.renderUnhandledExceptions(true); }
public void addErrorResponseInterceptors(List<ErrorResponse.Interceptor> list) { list.add(new InstanceInterceptor()); }
```

**Why.** API clients should always get machine-readable errors, never a container HTML page;
and secrets in exception messages must not leak.

## Testing with `RestTestClient` (7.0) and JsonUnit (7.1)

`RestTestClient` is the servlet-stack counterpart of `WebTestClient`:
`bindToController(...)` (unit, `tests/support/StandaloneSetup`), `bindToApplicationContext(...)`
(`WebContextIntegrationTest`) and `bindToServer()` (`tests/support/CatalogServer`, real HTTP to
an embedded Tomcat). `.json(...)` comparisons use JsonUnit when it is on the classpath (Spring
7.1; JSONassert is no longer maintained).

## Tests

* **unit**: service and record rules, JSpecify helpers, Jackson 3 module and mapper, versioned
  controller and QUERY search through standalone `RestTestClient`, `RetryTemplate`, exporters
  and the registrar on a `GenericApplicationContext`, problem handler and interceptor.
* **integration**: embedded Tomcat 11 with the real initializer (versioning, create, QUERY,
  exports, 500 problem, `instance`, retries over HTTP); a client application using the HTTP
  service groups against it; `@Retryable`/`@ConcurrencyLimit` through real proxies; the context
  hierarchy with `MockMvcTester` and `RestTestClient.bindToApplicationContext`.
* **regression**: golden files for both API versions, problems (404, unsupported version, 500),
  search, stats and both exports; named pins (default version, 1.0 POST rejected, ISO dates,
  `subtitle: null`, record property order, `instance` set, 502 after four attempts, flat problem
  format, unknown fields ignored, unknown genre is 400).

## How to run

A Spring MVC app without Boot is deployed to a servlet container, so its `main` is the small
embedded-Tomcat launcher [`tests/support/DevServer.java`](tests/support/DevServer.java); `make run` starts it.

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test            # or test-unit / test-integration / test-regression
make golden          # rewrite tests/regression/golden/* after an intended change
make run             # http://localhost:8080 (Ctrl+C to stop)
curl localhost:8080/api/books/1                                  # 1.0 + Deprecation/Sunset headers
curl -H 'API-Version: 2.0' localhost:8080/api/books/3
curl -X QUERY -H 'Content-Type: application/json' -d '{"genre":"fiction"}' localhost:8080/api/search
curl localhost:8080/api/export/markdown
```

## Upgrading from the previous major (Spring 6.2 to 7.x)

* **Baselines**: Jakarta EE 11 (Servlet 6.1: Tomcat 11, Jetty 12.1; Undertow is not supported),
  JPA 3.2, Bean Validation 3.1, JUnit 6 (JUnit 4 support deprecated), Kotlin 2.2. Java 17 is
  still the minimum.
* **Jackson 3** is the default; Jackson 2 support is deprecated. Move to `tools.jackson.*`,
  `JsonMapper.builder()`, `JacksonJsonHttpMessageConverter`. Expect alphabetical property order
  for plain classes (problem details here) and ISO dates.
* **Null safety**: JSpecify replaces `org.springframework.lang.Nullable` and JSR 305.
* **Removed**: `ListenableFuture` (use `CompletableFuture`), suffix pattern matching,
  `trailingSlashMatch`, path-extension content negotiation, `spring-jcl` (Apache Commons
  Logging 1.3 instead), `javax.annotation`/`javax.inject` support, theme support, OkHttp3.
* **7.1**: `HandlerMappingIntrospector` removed; `ProblemDetail.instance` no longer set;
  `RestTemplate` formally deprecated (use `RestClient`); JAXB not auto-detected for servers;
  5xx exceptions now recorded on the HTTP server observation; HTTP client timeout 0 means none.
* `HttpHeaders` no longer implements `MultiValueMap`; `PathMatcher` use in MVC is deprecated.
* Spring Retry users can switch to `@Retryable`/`RetryTemplate` in the core.
