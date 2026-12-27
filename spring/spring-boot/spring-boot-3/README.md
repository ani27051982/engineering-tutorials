# Spring Boot 3.5: Jakarta, ProblemDetail, RestClient, observability and virtual threads

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-boot-spring-boot-3.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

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
| Declarative HTTP interface clients (`@HttpExchange`) | 3.0 | `httpclient` | `PricingServiceTest`, `PricingIntegrationTest`, `PricingFailureIntegrationTest` |
| `RestClient` fluent client, `ClientHttpRequestFactoryBuilder` | 3.2 / 3.4 | `httpclient` | `PricingServiceTest`, `CatalogApiIntegrationTest` |
| `JdbcClient` | 3.2 | `jdbcclient` | `PersistenceIntegrationTest`, golden `report-authors.json` |
| Real databases through profiles (PostgreSQL, MySQL, Oracle, SQL Server); JPA, `JdbcClient` and `JdbcTemplate` on one table | 3.2 | `databases`, `application-<db>.yml`, `db/<db>/schema.sql` | `PersistenceOnH2Test`, `PersistenceOnDatabaseTest` (`make test-db`), `DatabaseDemoGoldenTest` |
| Micrometer Observation API | 3.0 | `observability` | `BookServiceTest`, `ObservabilityIntegrationTest` |
| Virtual threads (`spring.threads.virtual.enabled`) | 3.2 | `virtualthreads` | `VirtualThreadsIntegrationTest`, `ConfigurationAndThreadsTest` |
| AOT / GraalVM native runtime hints | 3.0 | `aot` | `RuntimeHintsTest` |
| Structured logging (ECS, GELF, Logstash, custom formatter) | 3.4 | `logging` | `CatalogLogFormatterTest`, `LoggingAndLifecycleIntegrationTest` |
| SSL bundles (PEM/JKS, `server.ssl.bundle`, client settings) | 3.1 | `ssl` | `SslBundleIntegrationTest`, `ActuatorInfoIntegrationTest` |
| Graceful shutdown (default since 3.4), `SmartLifecycle` phases | 2.3 / 3.4 | `lifecycle` | `LoggingAndLifecycleIntegrationTest` |
| `@ConditionalOnBooleanProperty` | 3.5 | `catalog.CatalogSeeder` | golden tests (seeded data) |
| Testing: `@MockitoBean`, `MockMvcTester` | 3.4 (Framework 6.2) | `tests/` | `BookControllerWebMvcTest`, `BookControllerStandaloneTest` |
| Docker Compose support, Testcontainers `@ServiceConnection` | 3.1 | README only | not used: they need Docker |

Tests: 43 unit, 45 integration, 19 regression (107, counting parameterised cases), plus 15 `database` tests that run with `make test-db DB=<db>`.

## The demo app

```
GET    /api/books[?author=]        books sorted by title
GET    /api/books/{id}             one book, or a 404 problem document
GET    /api/books/{id}/price       the book + a quote from the pricing service (HTTP interface client); 502 problem if that fails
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
one-off calls or custom status handling (`exchange` in `quoteFluent` gives you the raw response).

**When the remote service fails.** `PricingService.quote` treats a 404 as "not priced" and lets every
other failure propagate. The controller advice (`CatalogProblemHandler.handleRemoteFailure`) turns those
into one answer, a 502 problem. Its parameter is `RestClientException`, the parent of all of them,
because they do not share a more specific type:

| What the pricing service does | What the client throws |
|---|---|
| answers 5xx | `HttpServerErrorException` |
| answers a 4xx other than 404 | `HttpClientErrorException` |
| refuses the connection, or sends no answer within `catalog.pricing.timeout` | `ResourceAccessException` |
| sends a 200 and stops in the middle of the body | `RestClientException` |
| sends a 200 without a price (empty body, `{}`, `null`) | nothing: `PricingService` throws the `RestClientException` |

A handler for `HttpServerErrorException` alone looks complete, but a timeout has no status code, so it
would pass that handler by and end as a plain 500 that looks like a bug in our own service. Without any
handler, all five rows do. There is no retry here (Boot 4 has `@Retryable` in core Spring); the caller
waits for one timeout at most.

The last row is easy to miss. For a 200 with an empty body an HTTP interface method returns `null`, and
`Optional.of(null)` is a `NullPointerException` in our own code. `Optional.ofNullable` would hide it as
"not priced", which only a 404 means here. So `PricingService` checks that a price is really there.

**Common mistakes.** Ignoring a 404 with `retrieve().onStatus(...)` and then calling `body(...)`: the
404's own body is still converted, and an error document turns into a quote full of nulls (see
`PricingServiceTest.bothClientsIgnoreTheBodyOfA404`); `RestClient.create()` instead of the injected `RestClient.Builder` (you lose Boot's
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
(`BehaviourPinsTest.metricsNeverCarryTheHighCardinalityBookId`). Setting a tag only on success: a
Prometheus metric needs the same tag names on every sample, so a failed lookup has `outcome=failed`. Test with `TestObservationRegistry`.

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
The demo profile uses it. **Common mistakes:** a formatter that never looks at the event's exception, so
every stack trace is silently lost (ours writes it as `exception`); parsing human-readable logs with
regexes in the log pipeline.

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

## Databases (`databases`, `application-<db>.yml`, `db/<db>/schema.sql`)

**What.** The same catalogue on four real databases, PostgreSQL 17, MySQL 8.4, Oracle Database 23ai
Free and SQL Server 2022, through three data-access styles that share one `books` table:

* **Spring Data JPA with Hibernate 6.6**: the existing `catalog.Book` entity and `BookRepository`, unchanged.
* **`JdbcClient`** (Framework 6.1, auto-configured since Boot 3.2): `databases.BookJdbcClientRepository`,
  named parameters and records mapped by column name. The existing report in `jdbcclient` runs on every
  database too.
* **`JdbcTemplate`**, for comparison: `databases.BookJdbcTemplateRepository`, the same operations behind
  the same interface (`BookSqlRepository`), with positional parameters and a `RowMapper`.

H2 in memory stays the default. Without a database profile nothing changes: every existing test,
`make test` and `make run` behave exactly as before and need no server. A real database is opt-in
through a Spring profile.

| Profile | JDBC URL (default) | User / password (default) | Our namespace | Id column |
|---|---|---|---|---|
| none | embedded H2, a fresh in-memory database per context | `sa` / empty | `PUBLIC` | identity, created by Hibernate (`create-drop`) |
| `postgresql` | `jdbc:postgresql://localhost:5432/tutorial` | `tutorial` / `tutorial` | schema `t_springboot3` | `BIGINT GENERATED BY DEFAULT AS IDENTITY` |
| `mysql` | `jdbc:mysql://localhost:3306/` | `root` / `tutorial` | database `t_springboot3` | `BIGINT AUTO_INCREMENT` |
| `oracle` | `jdbc:oracle:thin:@//localhost:1521/FREEPDB1` | `system` / `tutorial` | schema-only user `T_SPRINGBOOT3` | `NUMBER(19) GENERATED BY DEFAULT AS IDENTITY` |
| `sqlserver` | `jdbc:sqlserver://localhost:1433;encrypt=true;trustServerCertificate=true;sendStringParametersAsUnicode=false` | `sa` / `Tutorial_Pass1` | database `t_springboot3` (schema `dbo`) | `BIGINT IDENTITY(1,1)` |

Every value comes from an environment variable with the local default as fallback, so CI (or your
own server) needs no file edits: `PG_HOST`, `PG_PORT`, `PG_DATABASE`, `PG_USER`, `PG_PASSWORD`;
`MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD`; `ORACLE_HOST`, `ORACLE_PORT`,
`ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD`; `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`,
`MSSQL_PASSWORD`. The defaults match `databases/docker-compose.yml` at the root of the repo.

Each `application-<db>.yml` does the same four things:

1. **Connection**: `spring.datasource.url`, `username`, `password` and `driver-class-name`. The drivers
   are `runtime` dependencies in `pom.xml` without a version: the Boot 3.5 BOM manages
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
   itself. Hibernate 6 has one dialect per database (`PostgreSQLDialect`, `MySQLDialect`, `OracleDialect`,
   `SQLServerDialect`, `H2Dialect`) that adapts to the server version. The old versioned names are
   deprecated (`MySQL8Dialect`) or moved out of core to `hibernate-community-dialects` (`PostgreSQL10Dialect`),
   so setting one by hand no longer helps.

Two profiles add a database-specific setting: Oracle sets a fetch size of 100 for `JdbcTemplate` (and
so `JdbcClient`, which runs on it) and Hibernate (its driver reads 10 rows per round trip by default), and SQL Server turns off
`sendStringParametersAsUnicode` because the columns are `VARCHAR` (with the default, every String
parameter is `NVARCHAR`, and under the server's default collation an index seek on `isbn` becomes a
scan of the whole index). That setting is safe only because the script creates the database with a
UTF-8 collation (SQL Server 2019+): with the default collation a `VARCHAR` column has a one-byte code
page, and a Japanese or Polish title comes back with question marks, without any error.

**How to run on each database.** Start the server once from the repository root, then pick the profile:

```bash
docker compose -f databases/docker-compose.yml up -d --wait postgresql   # or mysql, oracle, sqlserver

cd spring/spring-boot/spring-boot-3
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
jdbc:     reads Refactoring by Martin Fowler, JdbcTemplate reads the same row: true
jpa:      reads Domain-Driven Design by Eric Evans
jdbc:     copies of Refactoring set to 5, jpa reads 5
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

| Piece | Spring Boot 3.5 | Spring MVC 6 without Boot |
|---|---|---|
| `DataSource` and pool | `DataSourceAutoConfiguration`: a `HikariDataSource` from `spring.datasource.*` and `spring.datasource.hikari.*`, or embedded H2 when there is no URL | a `@Bean HikariDataSource` with URL, user, password and pool settings in Java |
| `JdbcTemplate`, `JdbcClient` | `JdbcTemplateAutoConfiguration` (`spring.jdbc.template.*`), `JdbcClientAutoConfiguration` (3.2+) | `@Bean new JdbcTemplate(dataSource)`, `@Bean JdbcClient.create(dataSource)` |
| `EntityManagerFactory` | `HibernateJpaAutoConfiguration`: scans the application's packages for entities, sets the naming strategy, `spring.jpa.*` | `LocalContainerEntityManagerFactoryBean` with `HibernateJpaVendorAdapter`, `packagesToScan` and the Hibernate properties |
| Transaction manager | `JpaTransactionManager`, `@Transactional` enabled | `@EnableTransactionManagement` and a `@Bean JpaTransactionManager` |
| Repositories | Spring Data JPA repositories found automatically | `@EnableJpaRepositories` |
| Schema script | `spring.sql.init.*` | a `DataSourceInitializer` with a `ResourceDatabasePopulator` |
| Exception translation | on for `@Repository` beans | a `PersistenceExceptionTranslationPostProcessor` bean |

The Spring MVC tutorials in `../../spring-mvc` build the same application without Boot, where all of
the right-hand column is code you write.

In tests, Boot 3.1+ can also start a database in Docker with Testcontainers and wire it in through
`@ServiceConnection`, with no profile at all. This repo uses the shared `databases/docker-compose.yml`
and profiles instead, so the same configuration serves `make run-db`, the demo and the tests.

**Common mistakes.** Setting `hibernate.dialect` to an old versioned dialect (deprecated or moved out of core in Hibernate 6);
`ddl-auto: create-drop` against a real database (it drops your tables, and with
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
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
make test            # unit + integration + regression
make test-unit       # also test-integration, test-regression
make golden          # rewrite tests/regression/golden/*.json, then review the diff
make test-db DB=postgresql   # database-tagged tests on a real database (also mysql, oracle, sqlserver)
make demo-db DB=mysql        # DatabaseDemo: JPA and JDBC on one table, prints and exits
make run-db DB=oracle        # the web app on a real database instead of H2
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
