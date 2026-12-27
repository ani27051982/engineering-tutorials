# Spring MVC 7: API versioning, HTTP service groups, Jackson 3 and resilience

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-mvc-spring-mvc-7.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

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
| Databases: `NamedParameterJdbcTemplate` and JPA with Hibernate 7.4, chosen by profile, on H2, PostgreSQL, MySQL, Oracle or SQL Server | Spring JDBC / ORM | `database` | `RepositoryContractIntegrationTest`, `DatabaseSettingsTest`, `DatabaseRegressionTest`, `RealDatabaseTest` |

Test counts: 57 unit, 65 integration, 28 regression (150 in total), plus 35 `database` tests that
run only with `make test-db DB=...`.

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
`problem`, `database` (+ `database.jdbc`, `database.jpa`). Tests in `tests/unit`,
`tests/integration`, `tests/regression` (+ `golden/`), `tests/database` and `tests/support`.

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
            groups.forEachClient((group, builder) -> builder
                    .baseUrl(env.getRequiredProperty("catalog.base-url"))
                    .requestFactory(requestFactory()));       // connect and read timeouts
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

**Common mistakes.** No timeouts: a `RestClient` has none by default, so a server that accepts the
connection and never answers holds the thread for ever; here every group allows 2 seconds to connect and
5 for the answer. `filterByName` narrows the *next* `forEach...` call only (the filter is reset
afterwards). The interfaces are proxies, so they are not found by component scanning; import them.

## Jackson 3 (`jackson3`, Spring 7.0)

**What.** Spring 7 uses Jackson 3 by default (`tools.jackson.*`; annotations stay in
`com.fasterxml.jackson.annotation`). `JsonMapper` is immutable and built with a builder;
serializers are `ValueSerializer`/`ValueDeserializer`; exceptions are unchecked.

```java
public static JsonMapper.Builder builder() {
    return JsonMapper.builder().addModule(new GenreJacksonModule())
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES); // off by default in Jackson 3, on in 2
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

## Databases (`database`, `database.jdbc`, `database.jpa`)

The catalogue can keep its books in three places, picked with a Spring profile. The in-memory
map is still the default, so `make test` and `make run` need no database at all. The `jdbc` and
`jpa` profiles store the books in a real database, through Spring JDBC or through Hibernate, both
wired by hand in Java config (no Spring Boot, no `application.properties`).

| | Version |
|---|---|
| Spring JDBC / Spring ORM | 7.1.1 (same release as Spring MVC) |
| Hibernate ORM | 7.4.15.Final (`org.hibernate.orm:hibernate-core`, `jakarta.persistence`, JPA 3.2) |
| Connection pool | HikariCP 7.1.0 |
| JDBC drivers | H2 2.5.252, PostgreSQL 42.7.14, MySQL Connector/J 26.10.0, Oracle `ojdbc17` 23.26.4.0.0, SQL Server `mssql-jdbc` 13.6.2.jre11 |

These are the versions Spring Boot 4.2.0 manages, as for the rest of this module.

### Three repository styles side by side

All three implement the new `catalog.BookStore` interface, which `BookService` now depends on; the
controllers do not change. The in-memory class keeps its old name, `BookRepository`, so code and
tests that write `new BookRepository()` still compile. One shared test contract (`tests/support/BookRepositoryContract`) runs against all
three.

| | In memory (default) | JdbcTemplate (`jdbc`) | JPA / Hibernate (`jpa`) |
|---|---|---|---|
| Class | `catalog.BookRepository` | `database.jdbc.JdbcBookRepository` | `database.jpa.JpaBookRepository` + `BookEntity` |
| Wiring | `CatalogConfig` | `JdbcConfig`: `NamedParameterJdbcTemplate`, `DataSourceTransactionManager` | `JpaConfig`: `LocalContainerEntityManagerFactoryBean`, `HibernateJpaVendorAdapter`, `JpaTransactionManager` |
| You write | Java collections code | every SQL statement and a `RowMapper` | an `@Entity` and JPQL; Hibernate writes the SQL |
| Null safety | `@NullMarked` package | `@NullMarked`; the nullable subtitle is bound with `Types.VARCHAR` | `@NullMarked`; `@Nullable` id and subtitle on the entity |
| Schema | none | `DROP` + `CREATE TABLE` per database (`Database.schemaStatements()`) | generated from the entity (`drop-and-create`) |
| New id | `AtomicLong` | identity column, read back with a `KeyHolder` | identity column, set on the entity by `persist` |
| Duplicate ISBN | accepted (a map has no constraint) | `DataIntegrityViolationException` (`DuplicateKeyException`) | `DataIntegrityViolationException` |
| Transactions | none | `@Transactional` | `@Transactional` |

The same query in each style:

```java
// In memory
return books.values().stream().filter(b -> b.isbn().equals(isbn)).findFirst();

// JdbcTemplate: plain SQL, named parameters, a RowMapper turns each row into a Book record.
// DataAccessUtils.optionalResult (Spring 6.1) fails if more than one row comes back.
return DataAccessUtils.optionalResult(jdbc.query(SELECT + " WHERE isbn = :isbn",
        new MapSqlParameterSource("isbn", isbn), ROW_MAPPER));

// JPA: JPQL over the entity, mapped back to the immutable Book
return entityManager.createQuery("SELECT b FROM BookEntity b WHERE b.isbn = :isbn", BookEntity.class)
        .setParameter("isbn", isbn).getResultStream().findFirst().map(BookEntity::toBook);
```

### Profiles and databases

| Setting | Values | Default |
|---|---|---|
| Spring profile (`SPRING_PROFILES_ACTIVE` or `-Dspring.profiles.active`) | `memory`, `jdbc`, `jpa` | none, which means in memory |
| `DB` (environment) or `-Ddb` | `h2`, `postgresql`, `mysql`, `oracle`, `sqlserver` | `h2` (in memory, no server) |

The in-memory bean carries `@Profile("!jdbc & !jpa")`, so it is active when no profile is set.
Everything that differs between the five databases is in one enum, `database.Database`.
`make run-main MAIN=com.tutorials.springmvc7.database.Database` prints its table:

| | H2 | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|---|
| Our namespace `t_springmvc7` is | a private in-memory database | a schema (`?currentSchema=`) | a database (`/t_springmvc7`) | a user without password, chosen per connection with `ALTER SESSION SET CURRENT_SCHEMA` | a database (`;databaseName=`) |
| Created with | nothing | `CREATE SCHEMA IF NOT EXISTS` | `CREATE DATABASE IF NOT EXISTS` | `CREATE USER IF NOT EXISTS ... NO AUTHENTICATION` | `IF DB_ID(...) IS NULL CREATE DATABASE` |
| Identity column | `GENERATED BY DEFAULT AS IDENTITY` | `GENERATED BY DEFAULT AS IDENTITY` | `AUTO_INCREMENT` | `NUMBER(19) GENERATED BY DEFAULT AS IDENTITY` | `IDENTITY(1,1)` |
| Text type | `VARCHAR(n)` | `VARCHAR(n)` | `VARCHAR(n)` | `VARCHAR2(n CHAR)` | `NVARCHAR(n)` |
| Hibernate 7.4 dialect (detected, not set) | `H2Dialect` | `PostgreSQLDialect` | `MySQLDialect` | `OracleDialect` | `SQLServerDialect` |
| Connection settings (environment, with defaults) | none | `PG_HOST`, `PG_PORT`, `PG_DATABASE`, `PG_USER`, `PG_PASSWORD` (`localhost:5432/tutorial`, tutorial/tutorial) | `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD` (`localhost:3306`, root/tutorial) | `ORACLE_HOST`, `ORACLE_PORT`, `ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD` (`localhost:1521/FREEPDB1`, system/tutorial) | `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`, `MSSQL_PASSWORD` (`localhost:1433`, sa/Tutorial_Pass1) |

The table is dropped and created again on every start, and the five seed books are inserted,
so ids always start at 1 and tests can run again and again. Only `t_springmvc7` is touched.

### Running on a database

Start a database from the repository root (`docker compose -f databases/docker-compose.yml up -d --wait postgresql`), then:

```bash
make run-main                                    # the three styles one after the other, on H2
make run-main DB=postgresql                      # the same on PostgreSQL
make run-main MAIN=com.tutorials.springmvc7.database.jdbc.JdbcBookRepository DB=mysql
make run-main MAIN=com.tutorials.springmvc7.database.jpa.JpaBookRepository DB=oracle
SPRING_PROFILES_ACTIVE=jdbc DB=sqlserver make run   # the whole web app on SQL Server
make test-db DB=postgresql                       # the "database" tests (also mysql, oracle, sqlserver, h2)
```

Each demo lists the five seed books, saves a new one (id 6), reads it back by id and by ISBN,
counts, then saves a duplicate ISBN on purpose: the database refuses it and the transaction rolls back,
while the in-memory map simply accepts it.

### JdbcTemplate or JPA?

| | JdbcTemplate | JPA / Hibernate |
|---|---|---|
| Control over SQL | complete: you see and tune every statement | Hibernate generates it; you can still write native SQL |
| Code to write | SQL, `RowMapper`, key handling | entity mapping; queries are short |
| Moving between databases | your DDL and some SQL differ per database | the dialect hides most differences |
| Updates | explicit `UPDATE` | change the object, commit (dirty checking) |
| Surprises | few: what you wrote is what runs | lazy loading, flush timing, the session cache |
| Good fit | reports, bulk work, tuned queries, simple tables | rich domain models with relations |

### Gotchas shown in the code

* `YEAR` is a reserved word in H2 2.x, so the column is `published_year` (and `@Column(name = "published_year")` on the entity).
* Plain Hibernate keeps field names as column names: `addedOn` would become a column `addedOn`. `@Column(name = "added_on")` matches the hand-written schema. Spring Boot's naming strategy would snake-case it for you; there is no Boot here.
* The genre is `@Enumerated(EnumType.STRING)`. The JPA default, `ORDINAL`, stores 0 and 1 and silently remaps every row if someone reorders the enum. A test checks the stored value is `FICTION`.
* `LocalDate` maps to SQL `DATE` on all five drivers (JDBC 4.2 `getObject(column, LocalDate.class)`), so no converter is needed.
* Hibernate 7 logs SQL errors under `org.hibernate.orm.jdbc` (Hibernate 5 and 6 used `org.hibernate.engine.jdbc.spi.SqlExceptionHelper`); `tests/logging.properties` mutes both, because the tests cause those errors on purpose.
* Text in any language: on SQL Server a `VARCHAR` column stores a `?` for every character outside its code page, without any error, so the columns are `NVARCHAR` (for Hibernate: `hibernate.use_nationalized_character_data`). On Oracle `VARCHAR2(255)` means 255 bytes, so a 255-character Russian title (510 bytes) is refused; `VARCHAR2(255 CHAR)` counts characters.
* `KeyHolder`: pass the key column name (`new String[] {"id"}`). Without it PostgreSQL returns every column of the new row and Oracle its `ROWID`. Read the key as `Number`: Oracle returns a `BigDecimal`.
* `queryForObject` throws when no row matches; `query(...).stream().findFirst()` gives an `Optional`.
* `@Transactional` only works through the Spring proxy, so calls from inside the same class are not transactional.
* Spring translates vendor errors (23505, ORA-00001, 1062, 2627) to `DataIntegrityViolationException`. For the JPA repository this needs `@Repository` plus a `PersistenceExceptionTranslationPostProcessor`.
* Hibernate 6 and 7 detect the dialect from the connection; the version-specific classes of Hibernate 5 (`MySQL8Dialect`, `Oracle12cDialect`) are gone, and setting `hibernate.dialect` only earns a deprecation warning. `RealDatabaseTest` checks which dialect was detected.
* The schema generation property is `jakarta.persistence.schema-generation.database.action` now; the `javax.` spelling is ignored.
* `JdbcClient` (Spring 6.1) is a fluent front for the same `NamedParameterJdbcTemplate`; this tutorial keeps the template so the three versions compare line by line.
* `BookService.add` is `synchronized` and rejects a taken ISBN with a 400 problem before the store is touched. The lock ends at the JVM, so with two servers on one database the unique constraint is the safety net, and `GlobalExceptionHandler` turns its `DataIntegrityViolationException` into the same 400 problem (`ConcurrentCreateIntegrationTest`).
* The columns hold 255 characters, so `BookService` refuses longer texts with a 400; the in-memory store alone would never have shown the problem.
* `IDENTITY` ids make Hibernate insert at once and disable insert batching; a `SEQUENCE` would batch.
* Stopping the embedded Tomcat can warn that the Oracle driver left threads running. The driver is in the web application here; in a real server put JDBC drivers in Tomcat's `lib` folder.
* Oracle stores an empty string as `NULL`.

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
* **database** (`tests/database`, tag `database`): `RealDatabaseTest` runs the repository
  contract, the demo goldens, the HTTP goldens and a dialect check on the database named by `DB`.
  `make test` never runs it; `make test-db DB=postgresql` (or mysql, oracle, sqlserver, h2) does.
  The repository contract itself (`RepositoryContractIntegrationTest`) runs on all three stores,
  H2 for the database ones, in the integration suite; `DatabaseRegressionTest` pins the demo
  output and replays the HTTP golden files with the `jdbc` and `jpa` profiles.

## How to run

A Spring MVC app without Boot is deployed to a servlet container, so its `main` is the small
embedded-Tomcat launcher [`tests/support/DevServer.java`](tests/support/DevServer.java); `make run` starts it.

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test            # or test-unit / test-integration / test-regression
make golden          # rewrite tests/regression/golden/* after an intended change
make run             # http://localhost:8080 (Ctrl+C to stop)
make test-db DB=mysql   # the database tests on a real server (see Databases)
make run-main        # the repository demo (MAIN=... picks another class with a main)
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
* Data access: Hibernate 7 implements JPA 3.2 and still detects the dialect; Hibernate's own
  SQL-error log category is now `org.hibernate.orm.jdbc`.
