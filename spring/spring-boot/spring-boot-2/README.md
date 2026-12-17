# Spring Boot 2.7: starters, auto-configuration, JPA and Actuator

Author: Animesh Kumar Dubey

A small **book catalogue** REST API that shows what the Spring Boot 2.x line is about. 2.7 is the last
2.x release: it introduced the auto-configuration imports file that Boot 3 requires, so it is also the
release to be on before moving to Boot 3.

| | Version |
|---|---|
| Spring Boot | 2.7.18 (last 2.x release, open-source support ended Nov 2023) |
| Spring Framework | 5.3.31 (managed by Boot) |
| Hibernate / Spring Data JPA | 5.6 / 2.7 |
| Java | 11 (`.java-version`); Boot 2.7 runs on Java 8 to 21 |
| Namespace | `javax.*` (Jakarta EE 8) |

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Starters and auto-configuration | 1.0 | whole app, `pom.xml` | `AutoConfigurationIntegrationTest` |
| Your own auto-configuration with `@AutoConfiguration` + `AutoConfiguration.imports` | **2.7** | `autoconfig` | `IsbnAutoConfigurationTest`, `AutoConfigurationIntegrationTest`, `BehaviourPinsTest` |
| Constructor-bound, validated `@ConfigurationProperties` (`@ConstructorBinding`, `@DefaultValue`) | 2.2 | `config` | `CatalogPropertiesBindingTest`, golden `about.json` |
| `@ConfigurationPropertiesScan` | 2.2 | `SpringBoot2TutorialApplication` | all context tests |
| Profiles, profile-specific files, profile groups, `spring.config.activate.on-profile` | 2.4 | `profiles`, `application*.yml` | `CatalogPropertiesBindingTest`, `DemoProfileIntegrationTest` |
| Spring Data JPA on H2 (derived queries, `@Query`) | 1.0 | `catalog` | `BookRepositoryDataJpaTest`, `CatalogApiIntegrationTest` |
| REST controller, Bean Validation, `@RestControllerAdvice` errors | 1.0 | `catalog` | `BookControllerStandaloneTest`, `BookControllerWebMvcTest`, golden errors |
| Actuator: custom `HealthIndicator`, `InfoContributor`, `@Endpoint` | 2.0 | `actuator` | `ActuatorComponentsTest`, `ActuatorIntegrationTest` |
| `management.info.env.enabled` (info properties now opt-in) | 2.6 | `application.yml` | `ActuatorIntegrationTest`, `BehaviourPinsTest` |
| `CommandLineRunner` seeding | 1.0 | `startup` | `DemoProfileIntegrationTest`, golden `books-list.json` |
| `@Scheduled` jobs behind a property | 1.0 | `scheduling` | `InventoryReportJobTest`, `DemoProfileIntegrationTest` |
| Test slices: `@WebMvcTest`, `@DataJpaTest`, `@JsonTest`, `@MockBean`, `ApplicationContextRunner` | 1.4 / 2.0 | `tests/` | the integration suite |

Tests: 41 unit, 23 integration, 13 regression (77 in total, counting parameterised cases).

## The demo app

```
GET    /api/books[?author=...]   all books sorted by title
GET    /api/books/{id}           one book (404 ApiError if unknown)
POST   /api/books                create (201 + Location); 400 validation / bad ISBN, 409 duplicate ISBN
DELETE /api/books/{id}           204, or 404
GET    /api/about                bound configuration + active profiles
GET    /actuator/health          includes the custom "catalog" component
GET    /actuator/info            info.* properties + the "catalog" contributor
GET    /actuator/catalogstats[/{author}]   custom endpoint
```

## Starters and auto-configuration

**What.** A *starter* is a dependency that brings a coherent set of libraries (`spring-boot-starter-web`
= Spring MVC + Tomcat + Jackson). *Auto-configuration* then looks at what is on the classpath and in the
environment and creates the beans you would otherwise write by hand: a `DataSource` because H2 is
present, an `EntityManagerFactory` because Hibernate is, a `DispatcherServlet` because Spring MVC is.

**Why.** No version juggling (the starter parent manages every version) and no boilerplate. You only
write configuration where you differ from the defaults.

```xml
<parent>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-parent</artifactId>
  <version>2.7.18</version>
</parent>
...
<artifactId>spring-boot-starter-web</artifactId>   <!-- no <version>: the parent decides -->
```

**When to use.** Always; when a default doesn't fit, override it with a property first and a bean of your own second.

**Common mistakes.** Adding a version to a managed dependency (you lose the tested combination);
excluding an auto-configuration instead of setting a property; forgetting that
`spring-boot-starter-validation` is no longer part of the web starter (since 2.3).

## Your own auto-configuration (`autoconfig`), new in 2.7

**What.** `IsbnAutoConfiguration` registers an `IsbnValidator` bean the way a reusable library would.
2.7 added the `@AutoConfiguration` annotation and the new registration file:

```java
@AutoConfiguration
@ConditionalOnProperty(prefix = "tutorial.isbn", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(IsbnProperties.class)
public class IsbnAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean               // the application's own bean wins
    public IsbnValidator isbnValidator(IsbnProperties properties) { ... }
}
```

```
# src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
com.tutorials.springboot2.autoconfig.IsbnAutoConfiguration
```

**Why.** Conditions make shared configuration polite: it backs off when the user defines their own
bean or switches it off. The imports file replaced the `EnableAutoConfiguration` key of
`META-INF/spring.factories`, which Boot 3 no longer reads.

**When to use.** For configuration shared by several applications (a company starter). Inside a single
app, a plain `@Configuration` class is enough.

**Common mistakes.** Registering it in `spring.factories` only (silently ignored after upgrading to 3);
letting component scanning pick the class up as well (put auto-configurations outside the scanned
packages in a real library; `@SpringBootApplication` filters out classes listed in the imports file);
forgetting `@ConditionalOnMissingBean`, so users cannot replace your bean.
Test them with `ApplicationContextRunner`, as `IsbnAutoConfigurationTest` does.

## Type-safe configuration (`config`)

**What.** `CatalogProperties` binds `catalog.*` into an immutable object through its constructor.

```java
@ConfigurationProperties(prefix = "catalog")
@ConstructorBinding          // required in Boot 2.x, implicit in Boot 3
@Validated
public class CatalogProperties {
    @NotBlank private final String name;
    @Min(1) @Max(500) private final int maxPageSize;
    ...
    public CatalogProperties(@DefaultValue("City Library") String name,
                             @DefaultValue("50") int maxPageSize,
                             @DefaultValue("14d") Duration loanPeriod, ...) { ... }
}
```

**Why.** One validated, documented, typed object instead of `@Value("${...}")` strings spread over the code.
Relaxed binding means `catalog.max-page-size`, `catalog.maxPageSize` and the environment variable
`CATALOG_MAXPAGESIZE` all work. `Duration` accepts `14d`, `336h` or `PT336H`.

**When to use.** Any group of related settings. Keep `@Value` for one-off values.

**Common mistakes.** Putting Bean Validation annotations on the constructor parameters: they are
silently ignored, because validation runs on the finished object; put them on the fields
(`CatalogPropertiesBindingTest.invalidValuesFailTheStartup` guards this). Forgetting
`@ConstructorBinding` in 2.x (binding then needs setters). Field initialisers as defaults (use `@DefaultValue`).

## Profiles (`profiles`, `application*.yml`)

**What.** `@Profile("demo")` / `@Profile("!demo")` beans, an `application-demo.yml` overlay, a profile
group (`spring.profiles.group.demo: seed`, 2.4) and a multi-document YAML block activated with
`spring.config.activate.on-profile: seed` (the 2.4 replacement for `spring.profiles` inside documents).

**Why.** Swap behaviour and settings per environment without `if` statements.

**When to use.** Environment differences (local/test/prod) and optional features.

**Common mistakes.** Using profiles for things that should be properties (feature flags with values);
using the pre-2.4 `spring.profiles:` key inside a document (rejected since 2.4); activating profiles
from inside a profile-specific file (not allowed since 2.4).

## Spring Data JPA, validation and error handling (`catalog`)

**What.** `BookRepository extends JpaRepository` with derived queries
(`findByAuthorIgnoreCaseOrderByTitleAsc`) and a JPQL `@Query`; `BookController` validates
`@Valid @RequestBody BookRequest`; `ApiErrorHandler` (`@RestControllerAdvice`) maps exceptions to a
uniform `ApiError` body (404, 400, 409).

**Why.** Spring Data removes repository boilerplate. A DTO keeps the API shape independent from the
table. Framework 5 has no standard error format (RFC 7807 `ProblemDetail` arrived in Framework 6 / Boot 3),
so 2.x apps define their own.

**When to use.** CRUD-style services on a relational database.

**Common mistakes.** Returning entities directly (leaks columns, lazy-loading exceptions); leaving
`spring.jpa.open-in-view` at its default `true`; relying only on an application-level duplicate check
(the database unique constraint is the real guarantee, see `BookRepositoryDataJpaTest`); echoing
exception messages from the JSON parser to clients.

## Actuator (`actuator`)

**What.** `CatalogHealthIndicator` (component `catalog` in `/actuator/health`), `CatalogInfoContributor`
(`catalog` in `/actuator/info`) and a custom endpoint `@Endpoint(id = "catalogstats")` with a
`@Selector` path variable.

```java
@Component
@Endpoint(id = "catalogstats")
public class CatalogStatsEndpoint {
    @ReadOperation public Map<String, Object> stats() { ... }                       // GET /actuator/catalogstats
    @ReadOperation public Map<String, Object> byAuthor(@Selector String author) { ... } // GET /actuator/catalogstats/{author}
}
```

**Why.** Health checks for load balancers and Kubernetes probes; "what is deployed here?" answers;
operational views without writing controllers.

**Common mistakes.** Forgetting `management.endpoints.web.exposure.include` (only `health` and `info`
are exposed by default); expecting `info.*` properties to appear in 2.6+ without
`management.info.env.enabled=true`; slow health checks (they run on every probe); `show-details: always`
in production.

## Startup runners and scheduling (`startup`, `scheduling`)

**What.** `CatalogSeeder implements CommandLineRunner` inserts sample books once the context is ready
(only when `catalog.seed=true`). `InventoryReportJob.run()` is a `@Scheduled(fixedDelayString = "${catalog.report.interval:PT1M}")`
method, activated by `SchedulingConfiguration` (`@EnableScheduling` behind `catalog.report.enabled`).

**Why.** Runners give a safe hook after startup; scheduling is built in, no Quartz needed for simple jobs.

**Common mistakes.** Putting `@EnableScheduling` on the main class, so background threads run in every
test; `fixedRate` when overlapping runs would be harmful; seeding unconditionally (duplicates on restart).

## Testing in Boot 2

* `ApplicationContextRunner`: mini contexts for auto-configuration and binding tests (unit suite).
* Standalone MockMvc: controller + advice with no context (unit suite).
* Slices: `@WebMvcTest` with `@MockBean`, `@DataJpaTest` (transaction rolled back after each test), `@JsonTest`.
* `@SpringBootTest(webEnvironment = RANDOM_PORT)` + `TestRestTemplate`: the real server.
* Regression: golden JSON files in `tests/regression/golden/` compared by `tests/support/Golden.java`,
  plus named "pin" tests in `BehaviourPinsTest`.

Tests live in the packages `unit`, `integration` and `regression`, outside the application package,
so every context test names the configuration explicitly (`@SpringBootTest(classes = ...)` or
`@ContextConfiguration(classes = ...)` for slices).

## How to run

```bash
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64   # the JDK in .java-version
make test              # unit + integration + regression
make test-unit         # one suite (also test-integration, test-regression)
make golden            # rewrite tests/regression/golden/*.json, then review the diff
make run               # mvn spring-boot:run with the "demo" profile on http://localhost:8080
curl localhost:8080/api/books
curl localhost:8080/actuator/health
```

## Upgrading from the previous major (Boot 1.5 to 2.x)

* Java 8 baseline, Spring Framework 5 (WebFlux arrives as `spring-boot-starter-webflux`).
* Actuator was redesigned: endpoints under `/actuator/*`, technology-neutral `@Endpoint`, Micrometer for metrics,
  only `health` and `info` exposed over HTTP by default.
* HikariCP is the default connection pool; Hibernate 5.2+; Spring Data `findOne` became `findById` returning `Optional`.
* Relaxed binding rules were tightened (canonical names are kebab-case) and `@ConfigurationProperties`
  validation needs `@Validated`.
* Within 2.x: 2.2 constructor binding and `@ConfigurationPropertiesScan`; 2.3 validation starter split
  out, graceful shutdown, liveness/readiness probes; 2.4 new config-data processing (`spring.config.import`,
  `spring.config.activate.on-profile`, profile groups); 2.6 circular references forbidden by default and
  info properties opt-in; 2.7 `@AutoConfiguration` and the `AutoConfiguration.imports` file.

Going to Boot 3: see `../spring-boot-3/README.md` (Java 17, `javax` to `jakarta`, ProblemDetail, Observation API).
