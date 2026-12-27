# Spring Boot 2.7: starters, auto-configuration, JPA and Actuator

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-boot-spring-boot-2.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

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
| Real databases through profiles (PostgreSQL, MySQL, Oracle, SQL Server); `JdbcTemplate` next to JPA on one table | 1.0 | `databases`, `application-<db>.yml`, `db/<db>/schema.sql` | `PersistenceOnH2Test`, `PersistenceOnDatabaseTest` (`make test-db`), `DatabaseDemoGoldenTest` |
| REST controller, Bean Validation, `@RestControllerAdvice` errors | 1.0 | `catalog` | `BookControllerStandaloneTest`, `BookControllerWebMvcTest`, golden errors |
| Actuator: custom `HealthIndicator`, `InfoContributor`, `@Endpoint` | 2.0 | `actuator` | `ActuatorComponentsTest`, `ActuatorIntegrationTest` |
| `management.info.env.enabled` (info properties now opt-in) | 2.6 | `application.yml` | `ActuatorIntegrationTest`, `BehaviourPinsTest` |
| `CommandLineRunner` seeding | 1.0 | `startup` | `DemoProfileIntegrationTest`, golden `books-list.json` |
| `@Scheduled` jobs behind a property | 1.0 | `scheduling` | `InventoryReportJobTest`, `DemoProfileIntegrationTest` |
| Test slices: `@WebMvcTest`, `@DataJpaTest`, `@JsonTest`, `@MockBean`, `ApplicationContextRunner` | 1.4 / 2.0 | `tests/` | the integration suite |

Tests: 42 unit, 40 integration, 14 regression (96 in total, counting parameterised cases), plus 15 `database` tests that run with `make test-db DB=<db>`.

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
using the pre-2.4 `spring.profiles:` key inside a document (2.4 to 2.7 still accept it with a warning,
Boot 3 refuses to start); activating profiles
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

**Check, then act.** Two requests can post the same ISBN at the same moment. Both checks find nothing,
both insert, and the constraint refuses one of them. `BookService.create` therefore also catches the
`DataIntegrityViolationException` and answers the same 409, where it would otherwise be a 500. `delete`
avoids the problem altogether: one `DELETE` statement whose row count says whether the book was there
(`CatalogApiIntegrationTest` sends eight requests at once for both).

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

**Common mistakes.** Forgetting `management.endpoints.web.exposure.include` (since 2.5 only `health`
is exposed by default); expecting `info.*` properties to appear in 2.6+ without
`management.info.env.enabled=true`; slow health checks (they run on every probe); `show-details: always`
in production.

## Startup runners and scheduling (`startup`, `scheduling`)

**What.** `CatalogSeeder implements CommandLineRunner` inserts sample books once the context is ready
(only when `catalog.seed=true`). `InventoryReportJob.run()` is a `@Scheduled(fixedDelayString = "${catalog.report.interval:PT1M}")`
method, activated by `SchedulingConfiguration` (`@EnableScheduling` behind `catalog.report.enabled`).

**Why.** Runners give a safe hook after startup; scheduling is built in, no Quartz needed for simple jobs.

**Common mistakes.** Putting `@EnableScheduling` on the main class, so background threads run in every
test; `fixedRate` for a job that needs a pause between runs (after a slow run the next one starts at
once; runs of one method do not overlap in either mode unless it is also `@Async`); seeding unconditionally (duplicates on restart).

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

## Databases (`databases`, `application-<db>.yml`, `db/<db>/schema.sql`)

**What.** The same catalogue on four real databases, PostgreSQL 17, MySQL 8.4, Oracle Database 23ai
Free and SQL Server 2022, through two data-access styles that share one `books` table:

* **Spring Data JPA with Hibernate 5.6**: the existing `catalog.Book` entity and `BookRepository`, unchanged.
* **`JdbcTemplate`**: `databases.BookJdbcRepository`, plain SQL with a `RowMapper` and a `KeyHolder`.

H2 in memory stays the default. Without a database profile nothing changes: every existing test,
`make test` and `make run` behave exactly as before and need no server. A real database is opt-in
through a Spring profile.

| Profile | JDBC URL (default) | User / password (default) | Our namespace | Id column |
|---|---|---|---|---|
| none | embedded H2, a fresh in-memory database per context | `sa` / empty | `PUBLIC` | identity, created by Hibernate (`create-drop`) |
| `postgresql` | `jdbc:postgresql://localhost:5432/tutorial` | `tutorial` / `tutorial` | schema `t_springboot2` | `BIGINT GENERATED BY DEFAULT AS IDENTITY` |
| `mysql` | `jdbc:mysql://localhost:3306/` | `root` / `tutorial` | database `t_springboot2` | `BIGINT AUTO_INCREMENT` |
| `oracle` | `jdbc:oracle:thin:@//localhost:1521/FREEPDB1` | `system` / `tutorial` | schema-only user `T_SPRINGBOOT2` | `NUMBER(19) GENERATED BY DEFAULT AS IDENTITY` |
| `sqlserver` | `jdbc:sqlserver://localhost:1433;encrypt=true;trustServerCertificate=true;sendStringParametersAsUnicode=false` | `sa` / `Tutorial_Pass1` | database `t_springboot2` (schema `dbo`) | `BIGINT IDENTITY(1,1)` |

Every value comes from an environment variable with the local default as fallback, so CI (or your
own server) needs no file edits: `PG_HOST`, `PG_PORT`, `PG_DATABASE`, `PG_USER`, `PG_PASSWORD`;
`MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD`; `ORACLE_HOST`, `ORACLE_PORT`,
`ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD`; `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`,
`MSSQL_PASSWORD`. The defaults match `databases/docker-compose.yml` at the root of the repo.

Each `application-<db>.yml` does the same four things:

1. **Connection**: `spring.datasource.url`, `username`, `password` and `driver-class-name`. The drivers
   are `runtime` dependencies in `pom.xml` without a version: the Boot 2.7 BOM manages
   `org.postgresql:postgresql`, `com.mysql:mysql-connector-j`, `com.oracle.database.jdbc:ojdbc11` and
   `com.microsoft.sqlserver:mssql-jdbc`.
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
   itself (`PostgreSQL10Dialect`, `MySQL8Dialect`, `Oracle12cDialect`, `SQLServer2016Dialect`, `H2Dialect`).

Two profiles add a database-specific setting: Oracle sets a fetch size of 100 for `JdbcTemplate` and
Hibernate (its driver reads 10 rows per round trip by default), and SQL Server turns off
`sendStringParametersAsUnicode` because the columns are `VARCHAR` (with the default, every String
parameter is `NVARCHAR`, and under the server's default collation an index seek on `isbn` becomes a
scan of the whole index). That setting is safe only because the script creates the database with a
UTF-8 collation (SQL Server 2019+): with the default collation a `VARCHAR` column has a one-byte code
page, and a Japanese or Polish title comes back with question marks, without any error.

**How to run on each database.** Start the server once from the repository root, then pick the profile:

```bash
docker compose -f databases/docker-compose.yml up -d --wait postgresql   # or mysql, oracle, sqlserver

cd spring/spring-boot/spring-boot-2
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
make test-db DB=postgresql     # the same persistence tests as on H2, with the postgresql profile
make demo-db DB=postgresql     # databases.DatabaseDemo: JPA and JdbcTemplate on one table, then exit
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
jpa:  saved "Refactoring", id generated: true
jdbc: inserted "Domain-Driven Design", id generated: true
jdbc: reads Refactoring by Martin Fowler (2018, 2 copies)
jpa:  reads Domain-Driven Design by Eric Evans
jdbc: copies of Refactoring set to 5, jpa reads 5
both: total copies agree: true
jdbc: duplicate isbn -> DuplicateKeyException
jpa:  duplicate isbn -> DataIntegrityViolationException
left for you to inspect: [Domain-Driven Design, Refactoring]
```

The demo first deletes its own two rows (so it can run again) and leaves them behind at the end on
purpose, so you can look at them with your own SQL client. The `demo` profile seeds the sample
books only into an empty table, so after `make demo-db` the web app from `make run-db` lists those
two rows instead of the samples. Run `DELETE FROM books` in the tutorial's namespace to get the
samples back on the next start.

**JPA or JdbcTemplate?**

| | Spring Data JPA + Hibernate | `JdbcTemplate` |
|---|---|---|
| You write | an entity and a repository interface | the SQL and a `RowMapper` |
| SQL | generated per dialect from method names and JPQL | yours, verbatim (keep it portable, or per profile) |
| New ids | `@GeneratedValue(strategy = IDENTITY)`, read back by Hibernate | `KeyHolder` plus the key column's name |
| Changes | dirty checking writes them on commit | an explicit `UPDATE` |
| Duplicate key | `DataIntegrityViolationException` | `DuplicateKeyException` (a subclass), on all five databases |
| Good for | loading and saving aggregates, CRUD | reports, bulk updates, exact control of the SQL |

Both use the same `DataSource` and Hikari pool, and inside one `@Transactional` method the same
connection and transaction: Boot's `JpaTransactionManager` exposes its JDBC connection to
`JdbcTemplate`, so a rollback undoes both (`PersistenceContract.oneTransactionCoversJpaAndJdbcWork`).

**What Boot configures for you, and what plain Spring MVC wires by hand.**

| Piece | Spring Boot 2.7 | Spring MVC 5 without Boot |
|---|---|---|
| `DataSource` and pool | `DataSourceAutoConfiguration`: a `HikariDataSource` from `spring.datasource.*` and `spring.datasource.hikari.*`, or embedded H2 when there is no URL | a `@Bean HikariDataSource` with URL, user, password and pool settings in Java |
| `JdbcTemplate` | `JdbcTemplateAutoConfiguration` (`spring.jdbc.template.*`) | `@Bean new JdbcTemplate(dataSource)` |
| `EntityManagerFactory` | `HibernateJpaAutoConfiguration`: scans the application's packages for entities, sets the naming strategy, `spring.jpa.*` | `LocalContainerEntityManagerFactoryBean` with `HibernateJpaVendorAdapter`, `packagesToScan` and the Hibernate properties |
| Transaction manager | `JpaTransactionManager`, `@Transactional` enabled | `@EnableTransactionManagement` and a `@Bean JpaTransactionManager` |
| Repositories | Spring Data JPA repositories found automatically | `@EnableJpaRepositories` |
| Schema script | `spring.sql.init.*` | a `DataSourceInitializer` with a `ResourceDatabasePopulator` |
| Exception translation | on for `@Repository` beans | a `PersistenceExceptionTranslationPostProcessor` bean |

The Spring MVC tutorials in `../../spring-mvc` build the same application without Boot, where all of
the right-hand column is code you write.

**Common mistakes.** `ddl-auto: create-drop` against a real database (it drops your tables, and with
two applications on one schema each drops the other's); forgetting that `IDENTITY` ids turn off
Hibernate's JDBC insert batching (use a sequence on PostgreSQL, Oracle or SQL Server when you insert in
bulk); asking for generated keys without naming the column (PostgreSQL returns the whole row, Oracle a
ROWID); relying on case-insensitive comparison, which MySQL and SQL Server's default collations give
you and PostgreSQL and Oracle do not (`lower()` on both sides, as the repositories do); quoting
identifiers in DDL (Oracle stores unquoted names upper case, PostgreSQL lower case, and Hibernate's
naming strategy expects unquoted `snake_case` names such as `published_year`); taking `VARCHAR(255)`
for 255 characters everywhere (Oracle and SQL Server count bytes, hence `VARCHAR2(255 CHAR)` and
`VARCHAR(765)` in their scripts); summing an `INT` column on SQL Server without a cast
(the sum is an `INT` too and fails above 2147483647, where the other databases widen it); changing columns in
`schema.sql` on a database that already has the table (it only creates what is missing: use Flyway or
Liquibase for migrations).

## How to run

```bash
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64   # the JDK in .java-version
make test              # unit + integration + regression
make test-unit         # one suite (also test-integration, test-regression)
make golden            # rewrite tests/regression/golden/*.json, then review the diff
make test-db DB=postgresql   # database-tagged tests on a real database (also mysql, oracle, sqlserver)
make demo-db DB=mysql        # DatabaseDemo: JPA and JDBC on one table, prints and exits
make run-db DB=oracle        # the web app on a real database instead of H2
make run               # mvn spring-boot:run with the "demo" profile on http://localhost:8080
curl localhost:8080/api/books
curl localhost:8080/actuator/health
```

## Upgrading from the previous major (Boot 1.5 to 2.x)

* Java 8 baseline, Spring Framework 5 (WebFlux arrives as `spring-boot-starter-webflux`).
* Actuator was redesigned: endpoints under `/actuator/*`, technology-neutral `@Endpoint`, Micrometer for metrics,
  only `health` and `info` exposed over HTTP by default (only `health` since 2.5).
* HikariCP is the default connection pool; Hibernate 5.2+; Spring Data `findOne` became `findById` returning `Optional`.
* Relaxed binding rules were tightened (canonical names are kebab-case) and `@ConfigurationProperties`
  validation needs `@Validated`.
* Within 2.x: 2.2 constructor binding and `@ConfigurationPropertiesScan`; 2.3 validation starter split
  out, graceful shutdown, liveness/readiness probes; 2.4 new config-data processing (`spring.config.import`,
  `spring.config.activate.on-profile`, profile groups); 2.6 circular references forbidden by default and
  info properties opt-in; 2.7 `@AutoConfiguration` and the `AutoConfiguration.imports` file.

Going to Boot 3: see `../spring-boot-3/README.md` (Java 17, `javax` to `jakarta`, ProblemDetail, Observation API).
