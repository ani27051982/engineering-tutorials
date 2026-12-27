# Spring Boot 4.2: modular starters, Jackson 3, API versioning and HTTP service groups

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-boot-spring-boot-4.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

The book catalogue from `../spring-boot-3`, moved to the Boot 4 line. Boot 4 runs on Spring
Framework 7, so the headline features come from both: API versioning and HTTP service groups
(Framework 7, configured by Boot from properties), Jackson 3, JSpecify null-safety, `@Retryable` in
core Spring, and a Boot split into small modules.

Each feature is a package under `src/main/java/com/tutorials/springboot4/`, with tests in `tests/`.

| | Version |
|---|---|
| Spring Boot | 4.2.0 (GA November 2026) |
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
| HTTP service groups: `@ImportHttpServices` + `spring.http.serviceclient.<group>.*` (base URL, timeouts, API version) | 4.0 (Framework 7.0) | `httpclients` | `PricingClientIntegrationTest`, `PriceControllerTest`, golden `price-1.json` |
| `@Retryable` / `@EnableResilientMethods` in Spring core | 4.0 (Framework 7.0) | `httpclients.PricingService` | `PricingClientIntegrationTest`, `PricingTimeoutIntegrationTest`, `PricingUnreachableIntegrationTest` |
| Jackson 3: `@JacksonComponent`, `JsonMapperBuilderCustomizer`, `spring.jackson.json.read.*` | 4.0 | `jackson3` | `JacksonComponentTest`, `BehaviourPinsTest` |
| JSpecify null-safety (`@NullMarked` packages, `@Nullable`) | 4.0 (Framework 7.0) | every `package-info.java` | compile-time; `BookControllerStandaloneTest` (nullable `genre`) |
| `ProblemDetail` from `ErrorResponseException`; 7.1 no longer fills `instance` | 3.0 / 7.1 | `catalog` | `WebMvcSliceTest`, golden `problem-*.json` |
| `@ConfigurationProperties` records; absent `Optional` binds to `Optional.empty()` | 4.1 | `config` | `CatalogPropertiesBindingTest`, golden `about.json` |
| Actuator health in its own module (`spring-boot-health`), probes on by default, `process` info | 4.0 (`process`: 3.3) | `actuator` | `PricingAndHealthTest`, `ActuatorIntegrationTest`, golden `health-catalog.json` |
| Testing: `RestTestClient`, `@AutoConfigureRestTestClient`, `@MockitoBean`, `MockMvcTester`, JUnit 6 | 4.0 | `tests/` | `ApplicationIntegrationTest`, `WebMvcSliceTest`, `JpaSliceTest` |
| Real databases through profiles (PostgreSQL, MySQL, Oracle, SQL Server); JPA, `JdbcClient` and `JdbcTemplate` on one table | 4.0 modules | `databases`, `application-<db>.yml`, `db/<db>/schema.sql` | `PersistenceOnH2Test`, `PersistenceOnDatabaseTest` (`make test-db`), `DatabaseDemoGoldenTest` |

Tests: 26 unit, 51 integration, 20 regression (97 in total, counting parameterised cases), plus 14 `database` tests that run with `make test-db DB=<db>`.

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
@Retryable(includes = {HttpServerErrorException.class, IOException.class},
        maxRetries = 2, delay = 50, multiplier = 2.0)
public PricedBook price(long bookId) { ... }
```

**What and why.** Framework 7 brought retries (and `@ConcurrencyLimit`) into `spring-core`; turn them on
with `@EnableResilientMethods`. No Spring Retry dependency, no AspectJ.

`includes` is matched against the exception and its causes. That matters here, because the failures
of one HTTP call do not share a type:

| What the pricing service does | What the client throws | Attempts | What our caller gets |
|---|---|---|---|
| answers 5xx | `HttpServerErrorException` | 3 | 502 |
| refuses the connection, or sends no answer within `read-timeout` | `ResourceAccessException`, cause `IOException` | 3 | 502 |
| sends a 200 and stops in the middle of the body | `RestClientException`, cause `IOException` | 3 | 502 |
| sends a 200 without a price (empty body, `{}`) | nothing: `PricingService` throws a `RestClientException` | 1 | 502 |
| answers 404 | `HttpClientErrorException.NotFound` | 1 | 404 |
| answers another 4xx | `HttpClientErrorException` | 1 | 502 |

The empty 200 is easy to miss: the generated client returns `null` for it, which would be a
`NullPointerException` in our own code. That is why `PriceQuote`'s components are `@Nullable`.

`PriceController` needs a handler for each of them. A handler for `HttpServerErrorException` alone looks
complete, but a timeout has no status code, so it would pass that handler by and end as a plain 500
that looks like a bug in our own service. The last handler takes `RestClientException`, the common
parent, and logs the cause. This lesson keeps one answer, 502, for "the pricing service failed"; a
gateway that wants to tell the two apart answers 504 Gateway Timeout for the timeout.

Retries multiply the timeout: with `read-timeout: 2s` a silent service holds the caller (and a server
thread) for three timeouts plus the delays, about 6.2 seconds, before the 502. Pick the timeout and
`maxRetries` together. `timeout` on `@Retryable` also helps: once that much time has passed no new
attempt starts (one that is already running is not cut short).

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
Kubernetes, and `management.info.process.enabled` (3.3) adds PID and memory to `/actuator/info`, since 4.1 also
uptime, time zone, locale and working directory.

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

## Databases (`databases`, `application-<db>.yml`, `db/<db>/schema.sql`)

**What.** The same catalogue on four real databases, PostgreSQL 17, MySQL 8.4, Oracle Database 23ai
Free and SQL Server 2022, through three data-access styles that share one `books` table:

* **Spring Data JPA with Hibernate 7.4**: the existing `catalog.Book` entity and `BookRepository`, unchanged.
* **`JdbcClient`**: `databases.BookJdbcClientRepository`, named parameters and records mapped by column
  name (the `genre` text converted to the enum on the way).
* **`JdbcTemplate`**, for comparison: `databases.BookJdbcTemplateRepository`, the same operations behind
  the same interface (`BookSqlRepository`), with positional parameters and a `RowMapper`.

H2 in memory stays the default. Without a database profile nothing changes: every existing test,
`make test` and `make run` behave exactly as before and need no server. A real database is opt-in
through a Spring profile.

| Profile | JDBC URL (default) | User / password (default) | Our namespace | Id column |
|---|---|---|---|---|
| none | embedded H2, a fresh in-memory database per context | `sa` / empty | `PUBLIC` | identity, created by Hibernate (`create-drop`) |
| `postgresql` | `jdbc:postgresql://localhost:5432/tutorial` | `tutorial` / `tutorial` | schema `t_springboot4` | `BIGINT GENERATED BY DEFAULT AS IDENTITY` |
| `mysql` | `jdbc:mysql://localhost:3306/` | `root` / `tutorial` | database `t_springboot4` | `BIGINT AUTO_INCREMENT` |
| `oracle` | `jdbc:oracle:thin:@//localhost:1521/FREEPDB1` | `system` / `tutorial` | schema-only user `T_SPRINGBOOT4` | `NUMBER(19) GENERATED BY DEFAULT AS IDENTITY` |
| `sqlserver` | `jdbc:sqlserver://localhost:1433;encrypt=true;trustServerCertificate=true;sendStringParametersAsUnicode=false` | `sa` / `Tutorial_Pass1` | database `t_springboot4` (schema `dbo`) | `BIGINT IDENTITY(1,1)` |

Every value comes from an environment variable with the local default as fallback, so CI (or your
own server) needs no file edits: `PG_HOST`, `PG_PORT`, `PG_DATABASE`, `PG_USER`, `PG_PASSWORD`;
`MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD`; `ORACLE_HOST`, `ORACLE_PORT`,
`ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD`; `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`,
`MSSQL_PASSWORD`. The defaults match `databases/docker-compose.yml` at the root of the repo.

Each `application-<db>.yml` does the same four things:

1. **Connection**: `spring.datasource.url`, `username`, `password` and `driver-class-name`. The drivers
   are `runtime` dependencies in `pom.xml` without a version: the Boot 4.2 BOM manages
   `org.postgresql:postgresql`, `com.mysql:mysql-connector-j`, `com.oracle.database.jdbc:ojdbc17` (the
   23ai driver for Java 17+) and `com.microsoft.sqlserver:mssql-jdbc`.
2. **Pool**: `spring.datasource.hikari.*` gives the pool a name, at most 5 connections, a 10 second
   connection timeout, and puts every connection into our namespace. JDBC calls that namespace a
   *schema* in PostgreSQL and Oracle (`hikari.schema`) and a *catalog* in MySQL and SQL Server, where
   it is a database (`hikari.catalog`, the driver's `USE`).
3. **Schema**: `spring.sql.init.mode: always` runs `db/<db>/schema.sql`, which creates the namespace and
   the table if they are missing, in each database's own DDL. Setting `spring.sql.init.username` and
   `password` makes Boot run the script on a connection of its own, outside the pool, so it can create
   the namespace before any pooled connection tries to enter it.
4. **Hibernate**: `spring.jpa.hibernate.ddl-auto: validate`. The script owns the DDL and Hibernate only
   checks that the entity matches the table, failing at startup if it does not. There is no
   `database-platform` or `hibernate.dialect`: Hibernate reads the JDBC metadata and picks the dialect
   itself. Since Hibernate 6 there is one dialect per database (`PostgreSQLDialect`, `MySQLDialect`, `OracleDialect`,
   `SQLServerDialect`, `H2Dialect`) that adapts to the server version. The old versioned names such as
   `MySQL8Dialect` or `PostgreSQL10Dialect` are no longer in Hibernate 7's core jar.

Two profiles add a database-specific setting: Oracle sets a fetch size of 100 for `JdbcTemplate` (and
so `JdbcClient`, which runs on it) and Hibernate (its driver reads 10 rows per round trip by default, and Hibernate 7 warns about it), and SQL Server turns off
`sendStringParametersAsUnicode` because the columns are `VARCHAR` (with the default, every String
parameter is `NVARCHAR`, and under the server's default collation an index seek on `isbn` becomes a
scan of the whole index). That setting is safe only because the script creates the database with a
UTF-8 collation (SQL Server 2019+): with the default collation a `VARCHAR` column has a one-byte code
page, and a Japanese or Polish title comes back with question marks, without any error.

**How to run on each database.** Start the server once from the repository root, then pick the profile:

```bash
docker compose -f databases/docker-compose.yml up -d --wait postgresql   # or mysql, oracle, sqlserver

cd spring/spring-boot/spring-boot-4
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test-db DB=postgresql     # the same persistence tests as on H2, with the postgresql profile
make demo-db DB=postgresql     # databases.DatabaseDemo: JPA, JdbcClient, JdbcTemplate on one table, then exit
make demo-db                   # the same demo on H2
make run-db DB=postgresql      # the web app (demo profile + postgresql) on http://localhost:8080
mvn spring-boot:run -Dspring-boot.run.profiles=mysql               # any profile by hand
PG_HOST=db.example.com PG_PASSWORD=secret make test-db DB=postgresql   # another server
```

Replace `postgresql` with `mysql`, `oracle` or `sqlserver`. `make test-db` runs the tests tagged
`database` (`-Dgroups=database -Ddb=<db>`); without `-Ddb` they are skipped, so `make test` never needs
a server. The tests empty the `books` table in our namespace only, and the demo deletes only its own
two rows, so both can be re-run and never touch the other tutorials sharing the server.

`make demo-db` prints (on H2; on a real database only the first two lines differ, which
`PersistenceOnDatabaseTest` checks):

```
database: H2
hibernate dialect: H2Dialect
jpa:      saved "Refactoring", id generated: true
jdbc:     inserted "Domain-Driven Design", id generated: true
jdbc:     reads Refactoring (SOFTWARE), JdbcTemplate reads the same row: true
jpa:      reads Domain-Driven Design, subtitle null
jdbc:     subtitle set, jpa reads Tackling Complexity in the Heart of Software
all three count the same rows: true
jdbc:     duplicate isbn -> DuplicateKeyException
jpa:      duplicate isbn -> DataIntegrityViolationException
left for you to inspect: Domain-Driven Design, Refactoring
```

The demo first deletes its own two rows (so it can run again) and leaves them behind at the end on
purpose, so you can look at them with your own SQL client. The `demo` profile seeds the sample
books only into an empty table, so after `make demo-db` the web app from `make run-db` lists those
two rows instead of the samples. Run `DELETE FROM books` in the tutorial's namespace to get the
samples back on the next start.

**JPA, JdbcClient or JdbcTemplate?**

| | Spring Data JPA + Hibernate | `JdbcClient` | `JdbcTemplate` |
|---|---|---|---|
| You write | an entity and a repository interface | the SQL | the SQL and a `RowMapper` |
| SQL | generated per dialect from method names and JPQL | yours, verbatim | yours, verbatim |
| Parameters | method arguments | named (`:isbn`) or positional | positional `?` (named: `NamedParameterJdbcTemplate`) |
| Rows | entities, tracked by the persistence context | records or beans mapped by column name (`query(BookRow.class)`) | whatever your `RowMapper` builds |
| New ids | `@GeneratedValue(strategy = IDENTITY)`, read back by Hibernate | `update(keyHolder, "id")` | `KeyHolder` and a `PreparedStatementCreator` naming `"id"` |
| Changes | dirty checking writes them on commit | an explicit `UPDATE` | an explicit `UPDATE` |
| Duplicate key | `DataIntegrityViolationException` | `DuplicateKeyException` (a subclass), on all five databases | the same |
| Good for | loading and saving aggregates, CRUD | most hand-written SQL: reports, projections, bulk updates | `batchUpdate`, `ConnectionCallback`, stored procedures |

All three use the same `DataSource` and Hikari pool (`JdbcClient` is a front for the auto-configured
`JdbcTemplate`), and inside one `@Transactional` method the same connection and transaction: Boot's
`JpaTransactionManager` exposes its JDBC connection to Spring JDBC, so a rollback undoes all three
(`PersistenceContract.oneTransactionCoversJpaAndJdbcWork`).

**What Boot configures for you, and what plain Spring MVC wires by hand.**

In Boot 4 each row comes from its own module, pulled in by `spring-boot-starter-data-jpa`:
`spring-boot-jdbc` (`DataSource`, pool, `JdbcTemplate`, `JdbcClient`, schema scripts), `spring-boot-hibernate`
(`EntityManagerFactory`), `spring-boot-data-jpa` (repositories) and `spring-boot-transaction`.

| Piece | Spring Boot 4.2 | Spring MVC 7 without Boot |
|---|---|---|
| `DataSource` and pool | `DataSourceAutoConfiguration`: a `HikariDataSource` from `spring.datasource.*` and `spring.datasource.hikari.*`, or embedded H2 when there is no URL | a `@Bean HikariDataSource` with URL, user, password and pool settings in Java |
| `JdbcTemplate`, `JdbcClient` | `JdbcTemplateAutoConfiguration` (`spring.jdbc.template.*`), `JdbcClientAutoConfiguration` | `@Bean new JdbcTemplate(dataSource)`, `@Bean JdbcClient.create(dataSource)` |
| `EntityManagerFactory` | `HibernateJpaAutoConfiguration`: scans the application's packages for entities, sets the naming strategy, `spring.jpa.*` | `LocalContainerEntityManagerFactoryBean` with `HibernateJpaVendorAdapter`, `packagesToScan` and the Hibernate properties |
| Transaction manager | `JpaTransactionManager`, `@Transactional` enabled | `@EnableTransactionManagement` and a `@Bean JpaTransactionManager` |
| Repositories | Spring Data JPA repositories found automatically | `@EnableJpaRepositories` |
| Schema script | `spring.sql.init.*` | a `DataSourceInitializer` with a `ResourceDatabasePopulator` |
| Exception translation | on for `@Repository` beans | a `PersistenceExceptionTranslationPostProcessor` bean |

The Spring MVC tutorials in `../../spring-mvc` build the same application without Boot, where all of
the right-hand column is code you write.

In tests, Boot (since 3.1) can also start a database in Docker with Testcontainers and wire it in through
`@ServiceConnection`, with no profile at all. This repo uses the shared `databases/docker-compose.yml`
and profiles instead, so the same configuration serves `make run-db`, the demo and the tests.

**The Oracle empty string.** Oracle stores `''` as `NULL`; every other database keeps an empty string.
`PersistenceContract.anEmptyStringIsStoredAsNullOnOracleOnly` shows it, and `BookService.add` turns a
blank subtitle into `null` so the application behaves the same everywhere. The `genre` column is a
`VARCHAR` with a `CHECK` constraint in every script, matching `@Enumerated(EnumType.STRING)`.

**Common mistakes.** Setting `hibernate.dialect` to an old versioned dialect (removed in Hibernate 7);
`ddl-auto: create-drop` against a real database (it drops your tables, and with
two applications on one schema each drops the other's); forgetting that `IDENTITY` ids turn off
Hibernate's JDBC insert batching (use a sequence on PostgreSQL, Oracle or SQL Server when you insert in
bulk); asking for generated keys without naming the column (PostgreSQL returns the whole row, Oracle a
ROWID); relying on case-insensitive comparison, which MySQL and SQL Server's default collations give
you and PostgreSQL and Oracle do not (`lower()` on both sides, as the repositories do); quoting
identifiers in DDL (Oracle stores unquoted names upper case, PostgreSQL lower case, and Hibernate's
naming strategy expects unquoted `snake_case` names such as `published_year`); taking `VARCHAR(255)`
for 255 characters everywhere (Oracle and SQL Server count bytes, hence `VARCHAR2(255 CHAR)` and
`VARCHAR(765)` in their scripts); changing columns in
`schema.sql` on a database that already has the table (it only creates what is missing: use Flyway or
Liquibase for migrations).

## How to run

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test            # unit + integration + regression
make test-unit       # also test-integration, test-regression
make golden          # rewrite tests/regression/golden/*.json, then review the diff
make test-db DB=postgresql   # database-tagged tests on a real database (also mysql, oracle, sqlserver)
make demo-db DB=mysql        # DatabaseDemo: JPA and JDBC on one table, prints and exits
make run-db DB=oracle        # the web app on a real database instead of H2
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
