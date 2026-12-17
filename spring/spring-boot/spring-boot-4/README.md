# Spring Boot 4.2: modular starters, Jackson 3, API versioning and HTTP service groups

Author: Animesh Kumar Dubey

The book catalogue from `../spring-boot-3`, moved to the Boot 4 line. Boot 4 runs on Spring
Framework 7, so the headline features come from both: API versioning and HTTP service groups
(Framework 7, configured by Boot from properties), Jackson 3, JSpecify null-safety, `@Retryable` in
core Spring, and a Boot split into small modules.

Each feature is a package under `src/main/java/com/tutorials/springboot4/`, with tests in `tests/`.

| | Version |
|---|---|
| Spring Boot | 4.2.0 (latest GA) |
| Spring Framework | 7.1.0 (managed by Boot) |
| Jackson | 3.1 (`tools.jackson.*`) |
| Hibernate / Hibernate Validator | 7.4 / 9.1 |
| Tomcat | 11.0 (Servlet 6.1) |
| JUnit / Mockito | 6.1 / 5.24 |
| Java | 21 (`.java-version`); Boot 4 needs Java 17+ |

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Modular starters and auto-configuration modules (`spring-boot-starter-webmvc`, `-restclient`, `-webmvc-test`, ...) | 4.0 | `pom.xml` | every Boot test (new test packages) |
| API versioning from `spring.mvc.apiversion.*`, `@GetMapping(version = ...)`, deprecation headers | 4.0 (Framework 7.0) | `versioning` | `BookControllerStandaloneTest`, `ApplicationIntegrationTest`, `BehaviourPinsTest`, golden `books-v*.json` |
| HTTP service groups: `@ImportHttpServices` + `spring.http.serviceclient.<group>.*` (base URL, timeouts, API version) | 4.0 (Framework 7.0) | `httpclients` | `PricingClientIntegrationTest`, golden `price-1.json` |
| `@Retryable` / `@EnableResilientMethods` in Spring core | 4.0 (Framework 7.0) | `httpclients.PricingService` | `PricingClientIntegrationTest` |
| Jackson 3: `@JacksonComponent`, `JsonMapperBuilderCustomizer`, `spring.jackson.json.read.*` | 4.0 | `jackson3` | `JacksonComponentTest`, `BehaviourPinsTest` |
| JSpecify null-safety (`@NullMarked` packages, `@Nullable`) | 4.0 (Framework 7.0) | every `package-info.java` | compile-time; `BookControllerStandaloneTest` (nullable `genre`) |
| `ProblemDetail` from `ErrorResponseException`; 7.1 no longer fills `instance` | 3.0 / 7.1 | `catalog` | `WebMvcSliceTest`, golden `problem-*.json` |
| `@ConfigurationProperties` records; absent `Optional` binds to `Optional.empty()` | 4.1 | `config` | `CatalogPropertiesBindingTest`, golden `about.json` |
| Actuator health in its own module (`spring-boot-health`), probes on by default, `process` info | 4.0 / 4.1 | `actuator` | `PricingAndHealthTest`, `ActuatorIntegrationTest`, golden `health-catalog.json` |
| Testing: `RestTestClient`, `@AutoConfigureRestTestClient`, `@MockitoBean`, `MockMvcTester`, JUnit 6 | 4.0 | `tests/` | `ApplicationIntegrationTest`, `WebMvcSliceTest`, `JpaSliceTest` |

Tests: 22 unit, 24 integration, 19 regression (65 in total).

Framework 7 features that need no Boot support (`BeanRegistrar`, `@ConcurrencyLimit`, the HTTP
`QUERY` method, `RetryTemplate`) are shown in `../../spring-mvc/spring-mvc-7`, so they are not
repeated here.

## The demo app

```
GET    /api/books[?genre=FICTION]   list (API-Version 1.0 or 2.0 decides the shape)
GET    /api/books/{id}              one book (1.0 or 2.0)
GET    /api/books/count             any version ("1.0+")
POST   /api/books                   2.0 only, validated
GET    /api/books/{id}/price        book + price from the "pricing" HTTP service group
GET    /api/about                   bound @ConfigurationProperties
GET    /actuator/health, /actuator/health/{liveness,readiness}, /actuator/info
GET    /fake-pricing/prices/{isbn}  demo profile only: a local stand-in for the pricing service
```

## Modular starters (`pom.xml`)

**What.** Boot 4 split `spring-boot-autoconfigure` into one module per technology
(`spring-boot-webmvc`, `spring-boot-restclient`, `spring-boot-jackson`, `spring-boot-health`, ...)
and added a matching starter and test starter for each.

```xml
<artifactId>spring-boot-starter-webmvc</artifactId>        <!-- was spring-boot-starter-web -->
<artifactId>spring-boot-starter-restclient</artifactId>    <!-- RestClient + HTTP service groups -->
<artifactId>spring-boot-starter-webmvc-test</artifactId>   <!-- @WebMvcTest, MockMvcTester -->
<artifactId>spring-boot-starter-data-jpa-test</artifactId> <!-- @DataJpaTest -->
<artifactId>spring-boot-resttestclient</artifactId>        <!-- @AutoConfigureRestTestClient -->
```

**Why.** Smaller applications and classpaths, clear ownership of each auto-configuration, and test
support that only appears when you ask for it.

**When to use.** Always on Boot 4. `spring-boot-starter-classic` and `spring-boot-starter-test-classic`
exist as a temporary bridge for big upgrades.

**Common mistakes.** Missing the test starter for a slice: the annotation does not exist without it.
Old imports: test annotations moved, for example
`org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest`,
`org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest`,
`org.springframework.boot.health.contributor.HealthIndicator`,
`org.springframework.boot.persistence.autoconfigure.EntityScan`.

## API versioning (`versioning`)

**What.** One URL, several representations, picked by a version that Boot reads from a header.

```yaml
spring:
  mvc:
    apiversion:
      use:
        header: API-Version
      default: "1.0"
      supported: ["1.0", "2.0"]
```

```java
@GetMapping(path = "/{id}", version = "1.0") public BookV1 getV1(@PathVariable long id) { ... }
@GetMapping(path = "/{id}", version = "2.0") public BookV2 getV2(@PathVariable long id) { ... }
@GetMapping(path = "/count", version = "1.0+") public Map<String, Long> count() { ... }  // baseline

@Bean   // Boot picks this bean up and plugs it into the version strategy
ApiVersionDeprecationHandler apiVersionDeprecationHandler() {
    StandardApiVersionDeprecationHandler handler = new StandardApiVersionDeprecationHandler();
    handler.configureVersion("1.0").setDeprecationDate(...).setSunsetDate(V1_SUNSET);
    return handler;
}
```

**Why.** Before Framework 7 every team invented its own scheme (`/v1/` paths, custom conditions).
Now routing, validation (unsupported version is a 400 problem), defaults and RFC 9745/8594
`Deprecation`/`Sunset` headers are built in.

**When to use.** Public APIs with clients you cannot upgrade in lock-step.

**Common mistakes.** Forgetting `supported` (or `detect-supported`), so a new version gives 400.
Expecting a 400 or 405 when a known version has no handler for a method: a 1.0 `POST` to a 2.0-only
endpoint is a 404 (pinned in `BehaviourPinsTest`). Using a plain `"1.0"` where `"1.0+"` was meant.

## HTTP service groups (`httpclients`)

**What.** `@ImportHttpServices` turns `@HttpExchange` interfaces into beans, grouped by name. Boot
configures each group's `RestClient` from properties, including the API version it sends.

```java
@ImportHttpServices(group = "pricing", types = PriceClient.class)
public class HttpClientsConfiguration { }
```

```yaml
spring:
  http:
    serviceclient:
      pricing:
        base-url: http://localhost:8080/fake-pricing
        read-timeout: 2s
        apiversion:
          default: "2.0"
          insert:
            header: API-Version
```

**Why.** Boot 3 needed a hand-written `HttpServiceProxyFactory` bean per client. Now it is one
annotation, and the settings live with the other configuration.

**When to use.** Calling other HTTP services you own or that have stable contracts.

**Common mistakes.** The default version property is `apiversion.default`, not `default-version`
(the Java field is `defaultVersion` but carries `@Name("default")`). With the wrong name nothing
fails at startup: the header is just missing. `PricingClientIntegrationTest` catches this because the
fake server answers 400 without it.

## `@Retryable` in core Spring (`httpclients.PricingService`)

```java
@Retryable(includes = {HttpServerErrorException.class, ResourceAccessException.class},
        maxRetries = 2, delay = 50, multiplier = 2.0)
public PricedBook price(long bookId) { ... }
```

**What and why.** Framework 7 brought retries (and `@ConcurrencyLimit`) into `spring-core`; turn them on
with `@EnableResilientMethods`. No Spring Retry dependency, no AspectJ.

**When to use.** Idempotent calls that fail for transient reasons (5xx, timeouts).

**Common mistakes.** Retrying 4xx answers (the test `notFoundIsNotRetried` pins one request only);
`maxRetries` counts retries, so 2 means 3 attempts; calling the method from inside the same class
bypasses the proxy.

## Jackson 3 (`jackson3`)

**What.** Boot 4 uses Jackson 3: package `tools.jackson`, immutable `JsonMapper`, unchecked
`JacksonException`. `@JsonComponent` became `@JacksonComponent`, `Jackson2ObjectMapperBuilderCustomizer`
became `JsonMapperBuilderCustomizer`, and JSON-only features moved to `spring.jackson.json.read/write.*`.

```java
@JacksonComponent
public class GenreJacksonComponent {
    public static class Serializer extends ValueSerializer<Genre> { ... }     // was JsonSerializer
    public static class Deserializer extends ValueDeserializer<Genre> { ... } // was JsonDeserializer
}

@Bean
JsonMapperBuilderCustomizer keepDeclarationOrder() {
    return builder -> builder.disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY);
}
```

**Why.** Jackson 3 is the maintained line, with saner defaults (ISO dates, no checked exceptions).

**When to use.** Always on Boot 4. Boot 4 can still run Jackson 2 for a while (deprecated support).

**Common mistakes.** Jackson 3 sorts properties of plain classes alphabetically by default (records
keep their order); this app turns that off, which is why the problem documents keep
`title, status, detail` order. A primitive record component missing from the JSON now fails the
request (`missingPrimitiveFailsInJackson3`); use a wrapper type if it is optional.

## Null-safety with JSpecify

Every package has `@NullMarked` in `package-info.java`, so everything is non-null unless marked
`@Nullable` (`org.jspecify.annotations`). Spring 7 and Boot 4 annotate their own APIs the same way, so
IDEs and NullAway see, for example, that `@RequestParam(required = false) @Nullable Genre genre` may
be null. Mistake to avoid: mixing the old `org.springframework.lang.Nullable` (deprecated) with JSpecify.

## Problem details (`catalog`)

`BookNotFoundException extends ErrorResponseException` carries its own `ProblemDetail` with a
`bookId` property. `spring.mvc.problemdetails.enabled=true` makes Boot render Spring MVC's own
errors (validation, unsupported version) the same way. Since Framework 7.1 `instance` is no longer
filled in automatically: compare the golden `problem-*.json` files with the Boot 3 ones. Set it
yourself (an `ErrorResponse.Interceptor` does it in `spring-mvc-7`) if clients rely on it.

## Configuration properties (`config`)

```java
@ConfigurationProperties("catalog")
public record CatalogProperties(@DefaultValue("Book Catalogue") String name, Optional<String> motto,
        @DefaultValue List<String> featuredAuthors, @DefaultValue("10m") Duration priceCacheTtl) { }
```

Since Boot 4.1 an absent `Optional` binds to `Optional.empty()`, never `null`
(`CatalogPropertiesBindingTest`). Mistake to avoid: testing binding through a whole context when
`Binder` alone is enough and much faster.

## Actuator (`actuator`)

`CatalogHealthIndicator` extends `org.springframework.boot.health.contributor.AbstractHealthIndicator`
(the health API is now its own module). Liveness and readiness groups are on by default, not only on
Kubernetes, and `management.info.process.enabled` (4.1) adds PID and memory to `/actuator/info`.

## Testing in Boot 4

* `@SpringBootTest` no longer gives you `TestRestTemplate` or `MockMvc` by itself; add
  `@AutoConfigureRestTestClient` (or `@AutoConfigureMockMvc`) and inject `RestTestClient`.
* `@MockBean`/`@SpyBean` are gone: use `@MockitoBean`/`@MockitoSpyBean` (`BehaviourPinsTest.mockBeanIsGone`).
  Plain `@Mock` fields need `@ExtendWith(MockitoExtension.class)`.
* `RestTestClient.bindToController(...)` tests one controller without Boot (`BookControllerStandaloneTest`).
* `support.FakePricingServer` is a JDK `HttpServer` shared by all Boot tests, registered with
  `@DynamicPropertySource`, so the cached Spring context always points at a live server.
* The tests live outside the application package, so `@SpringBootTest(classes = ...)` and
  `@ContextConfiguration(classes = ...)` name the application class.

## How to run

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test            # unit + integration + regression
make test-unit       # also test-integration, test-regression
make golden          # rewrite tests/regression/golden/*.json, then review the diff
make run             # demo profile on http://localhost:8080 (fake pricing service included)
curl localhost:8080/api/books/1
curl -H 'API-Version: 2.0' localhost:8080/api/books/3
curl localhost:8080/api/books/1/price
```

## Upgrading from the previous major (Boot 3.5 to 4.x)

1. Upgrade to the latest 3.5 first and remove every deprecation warning (deprecated 3.x APIs are gone).
2. Java 17 is still the minimum; Jakarta EE 11 (Servlet 6.1, Tomcat 11, Hibernate 7, Validator 9).
3. Swap starters for the modular ones (`spring-boot-starter-web` to `-webmvc`, add `-restclient`,
   and the per-technology test starters). `spring-boot-starter-classic` helps during the move.
4. Fix imports of moved classes (test slices, `HealthIndicator`, `EntityScan`, `LocalServerPort`).
5. Jackson 3: `com.fasterxml.jackson` to `tools.jackson` (annotations stay in
   `com.fasterxml.jackson.annotation`), `@JsonComponent` to `@JacksonComponent`, customizers renamed,
   `spring.jackson.parser/generator.*` to `spring.jackson.json.read/write.*`. Check for property-order changes.
6. Replace `@MockBean` with `@MockitoBean`; add `@AutoConfigureRestTestClient` or `@AutoConfigureMockMvc` where tests
   relied on `@SpringBootTest` providing them.
7. `RestTemplate` is deprecated (4.2): move to `RestClient` or HTTP service groups.
8. Replace custom versioning and hand-made `HttpServiceProxyFactory` beans with the built-in support.
9. Run `spring-boot-properties-migrator` once to find renamed properties.

Previous major: `../spring-boot-3/README.md`.
