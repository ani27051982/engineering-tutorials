# Spring MVC 6: Jakarta EE, problem details, HTTP interfaces and RestClient

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-mvc-spring-mvc-6.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

The book-catalogue API of `../spring-mvc-5`, rebuilt with **plain Spring Framework 6.2 Web MVC**
(no Spring Boot) on Java 17. Each feature that Spring 6.0, 6.1 or 6.2 added to Web MVC lives in
its own package, with a runnable example and unit, integration and regression tests.

| | Version |
|---|---|
| Spring Framework | 6.2.19 (latest 6.2 patch; 6.2 is the last 6.x feature line) |
| Spring Boot | not used: the app boots through a `WebApplicationInitializer` (classic WAR) |
| Java | 17 (Spring 6's minimum; see `.java-version`) |
| Servlet API / container | Servlet 6.0, `jakarta.servlet` namespace (Jakarta EE 10); embedded Tomcat 10.1.55 for tests and `make run` only |
| JSON | Jackson 2.21.4 |
| Bean Validation | Jakarta Validation 3.0 with Hibernate Validator 8.0.3.Final |
| Observability | Micrometer Observation 1.15.12 |
| Tests | JUnit 5.12, Mockito 5.17, AssertJ 3.27 (`MockMvcTester`), JSONassert, Spring TestContext |

Library versions are the ones Spring Boot 3.5.16 manages for Spring Framework 6.2.19.

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Jakarta EE namespace (`jakarta.servlet`, `jakarta.validation`), Java 17 baseline, records | 6.0 | `bootstrap`, `catalog` | `CatalogDomainTest`, all integration tests |
| RFC 9457 problem details: `ProblemDetail`, `ErrorResponse`, `ErrorResponseException`, `ResponseEntityExceptionHandler` | 6.0 | `problem`, `multipart` | `BookControllerTest`, `ServletFeaturesTest`, golden `problem-*.json` |
| Built-in method validation of `@PathVariable` / `@RequestParam` constraints (`HandlerMethodValidationException`) | 6.1 | `rest`, `problem` | `BookControllerTest`, golden `problem-method-validation.json` |
| Bean Validation on records (`@Valid @RequestBody` record) | 6.0 (Java 17) | `rest`, `validation` | `ValidationTest`, golden `problem-body-validation.json` |
| Record / constructor binding of query parameters, nested records, `@BindParam` | 6.1 | `binding` | `BindingAndHttpInterfaceTest`, golden `search-sorted-by-title.json` |
| HTTP interface clients: `@HttpExchange` + `HttpServiceProxyFactory` (+ `RestClientAdapter` 6.1) | 6.0 / 6.1 | `httpinterface` | `HttpClientsIntegrationTest` |
| `@HttpExchange` interfaces implemented by controllers (server side) | 6.1 | `httpinterface` | `BindingAndHttpInterfaceTest`, golden `catalog-summary.json` |
| `RestClient` (fluent synchronous client): `retrieve`, `exchange`, decoding `ProblemDetail` | 6.1 | `restclient` | `HttpClientsIntegrationTest` |
| `PathPatternParser` by default, no trailing-slash match; `UrlHandlerFilter` | 6.0 / 6.2 | `pathmatching` | `ServletFeaturesTest`, `ServletStackIntegrationTest`, `BehaviourPinsTest` |
| Observability: `ServerHttpObservationFilter` + Micrometer `ObservationHandler` | 6.0 | `observability` | `ObservationHandlerTest`, `ServletStackIntegrationTest`, golden `observed-requests.json` |
| `@RequestPart` multipart (JSON part + file part) on the container's parser | 3.1 (Commons FileUpload resolver removed in 6.0) | `multipart` | `ServletFeaturesTest`, `ServletStackIntegrationTest` |
| HTML fragment rendering for htmx: `FragmentsRendering` | 6.2 | `fragments` | `ServletFeaturesTest`, golden `fragments.html` |
| `MockMvcTester` (AssertJ MockMvc) and `@MockitoBean` | 6.2 | tests only | `BookControllerTest`, `MockitoBeanIntegrationTest` |
| Databases: `NamedParameterJdbcTemplate` and JPA with Hibernate 6.6 (`jakarta.persistence`), chosen by profile, on H2, PostgreSQL, MySQL, Oracle or SQL Server | Spring JDBC / ORM | `database` | `RepositoryContractIntegrationTest`, `DatabaseSettingsTest`, `DatabaseRegressionTest`, `RealDatabaseTest` |

Test counts: 48 unit, 54 integration, 25 regression (127 in total), plus 33 `database` tests that
run only with `make test-db DB=...`.

## The demo application

```
GET    /api/books?author=&limit=     list (limit 1..100 validated by Spring MVC itself)
GET    /api/books/{id}               one book ({id} must be positive)
POST   /api/books, PUT /api/books/{id}, DELETE /api/books/{id}
GET    /api/books/search?q=&years.from=&years.to=&sort=ID|TITLE|YEAR   record binding
GET    /api/catalog/summary, /api/catalog/titles?author=                @HttpExchange controller
POST   /api/books/{id}/cover (multipart: metadata JSON + image file), GET /api/books/{id}/cover
GET    /ui/books                     HTML page, or two fragments with HX-Request: true
GET    /ops/requests                 what the observation handler recorded
```

Source layout (`src/main/java/com/tutorials/springmvc6/`): `bootstrap`, `catalog`, `rest`,
`validation`, `problem`, `binding`, `httpinterface`, `restclient`, `pathmatching`,
`observability`, `multipart`, `fragments`, `database` (+ `database.jdbc`, `database.jpa`). Tests
in `tests/unit`, `tests/integration`, `tests/regression` (+ `golden/`), `tests/database` and
`tests/support`.

## Jakarta EE and Java 17 (`bootstrap`, `catalog`)

**What.** Same `WebApplicationInitializer` as Spring 5, with `jakarta.servlet.*` imports. The
domain is records (`Book`, `BookRequest`, `BookSearch`, ...), switch expressions, text blocks,
`Stream.toList()`.

```java
public record Book(Long id, String title, String author, String isbn, int year) {
    public Book {                                    // compact constructor: validate and normalise
        Objects.requireNonNull(title, "title");
        isbn = canonicalIsbn(Objects.requireNonNull(isbn, "isbn"));
    }
}
```

**Why.** Java EE moved to the Eclipse Foundation as Jakarta EE and had to rename `javax.*` to
`jakarta.*` (Jakarta EE 9). Spring 6 adopted it (and Java 17) in one step.

**Common mistakes.** Mixing `javax.*` and `jakarta.*` libraries (e.g. Hibernate Validator 6 with
Spring 6: validation silently does nothing); deploying to Tomcat 9; forgetting `-parameters`
(Spring 6.1 no longer reads parameter names from debug info).

## Problem details, RFC 9457 (`problem`, `multipart`)

**What.** Errors are `application/problem+json`:

```json
{ "type": "https://catalog.example.org/problems/book-not-found", "title": "Book not found",
  "status": 404, "detail": "No book with id 99", "instance": "/api/books/99", "bookId": 99 }
```

`GlobalExceptionHandler extends ResponseEntityExceptionHandler`: every Spring MVC exception
already comes with a `ProblemDetail`; we return our own for domain exceptions and add an
`errors` map to the two validation exceptions. `CoverNotFoundException extends
ErrorResponseException` describes itself and needs no handler.

```java
@ExceptionHandler(BookNotFoundException.class)
public ProblemDetail bookNotFound(BookNotFoundException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    problem.setType(ProblemTypes.BOOK_NOT_FOUND);
    problem.setProperty("bookId", ex.id());
    return problem;
}
```

**Why.** One standard, documented error format instead of every team's own `ApiError`
(spring-mvc-5); clients branch on `type`.

**The race behind the 409.** `BookService` looks for the ISBN before it saves. Its methods are
`synchronized`, because two requests at the same moment could otherwise both find it free. That lock
ends at the JVM: with two servers on one database the UNIQUE constraint stops the second insert,
and the handler for `DataIntegrityViolationException` answers with the same `duplicate-isbn` problem
(`ConcurrentCreateIntegrationTest`).

**Common mistakes.** Leaving `type` as `about:blank` for domain errors; putting secrets in
`detail`; passing on Spring's message for a value it could not convert (`sort=title`), which names
your Java classes; forgetting that without a `ResponseEntityExceptionHandler` advice, Spring MVC
exceptions are rendered by `DefaultHandlerExceptionResolver` (status only, no body) unless
problem details are enabled.

## Built-in method validation (`rest`, Spring 6.1)

**What.** Constraints directly on handler parameters are enforced by Spring MVC:

```java
@GetMapping
public List<Book> list(@RequestParam(required = false) String author,
                       @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) { ... }
@GetMapping("/{id}")
public ResponseEntity<Book> get(@PathVariable @Positive long id) { ... }
```

A violation raises `HandlerMethodValidationException` (rendered as a 400 problem).

**Why.** Before 6.1 this needed `@Validated` on the class (an AOP proxy) and produced a
`ConstraintViolationException` (a 500 unless handled), or manual checks as in spring-mvc-5.

**Common mistakes.** In a method that also has constrained parameters, a failing
`@Valid @RequestBody` is reported as `HandlerMethodValidationException`, *not*
`MethodArgumentNotValidException` (handle both, as `GlobalExceptionHandler` does; tested by
`invalidBodyOnUpdateIsReportedByMethodValidation`). Keeping `@Validated` on the controller: it switches
the built-in validation off for that class. A `MethodValidationPostProcessor` proxy then validates
instead and throws `ConstraintViolationException`, a 500 unless handled; without that bean the
parameter constraints are not checked at all. Remove the annotation. Trusting `@NotBlank` with Unicode spaces: it uses `String.trim()`,
so a title of one U+2003 passes (`BookRequest` strips first).

## Record binding (`binding`, Spring 6.1)

**What.** `search(BookSearch search)` binds the query string through the record's constructor;
the nested `YearRange` record is created from `years.from` / `years.to`; `@BindParam("q")` maps
the `q` parameter to the `author` component.

```java
public record BookSearch(@BindParam("q") String author, YearRange years, SortOrder sort) { ... }
// GET /api/books/search?q=walls&years.from=2000&sort=TITLE
```

**Why.** Immutable criteria objects, no setters, no half-filled objects.

**Common mistakes.** Expecting unknown parameters to fail (they are ignored); lower-case enum
values (`sort=title` fails conversion, 400).

## HTTP interfaces (`httpinterface`, 6.0 client / 6.1 server + RestClient)

**What.** An interface annotated with `@HttpExchange` describes endpoints. `HttpServiceProxyFactory`
turns it into a client; a controller can implement the same interface (6.1).

```java
@HttpExchange(url = "/api/catalog", accept = "application/json")
public interface CatalogApi {
    @GetExchange("/summary") CatalogSummary summary();
    @GetExchange("/titles")  List<String> titles(@RequestParam(required = false) String author);
}

@RestController public class CatalogApiController implements CatalogApi { ... }   // server

RestClient rest = RestClient.builder().baseUrl(url).requestFactory(requestFactory()).build();
CatalogApi api = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest))
        .build().createClient(CatalogApi.class);                                 // client
```

**Why.** A declarative, compile-checked client (like Feign) built into Spring.

**Common mistakes.** No timeouts: a `RestClient` has none by default, so a server that accepts the
connection and never answers holds the thread for ever. `HttpInterfaceClients.requestFactory()`
allows 2 seconds to connect and 5 for the answer (`bothClientsGiveUpOnAServerThatNeverAnswers`). Sharing one interface between services that evolve separately (couples
their releases); expecting `void` methods to report 404 (any 4xx/5xx throws
`RestClientResponseException`); creating a new factory per call. Spring 7 adds a registry that
creates these clients as beans (see spring-mvc-7).

## RestClient (`restclient`, Spring 6.1)

**What.** `BookRestClient` uses `retrieve().body(...)` for the happy path, `exchange(...)` to turn
404 into `Optional.empty()`, and decodes error bodies as `ProblemDetail` into a
`CatalogProblemException`.

```java
return rest.get().uri("/api/books/{id}", id)
        .exchange((request, response) -> {
            if (response.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)) {
                return Optional.empty();
            }
            if (response.getStatusCode().isError()) {
                throw problemOf(response);          // a CatalogProblemException
            }
            return Optional.ofNullable(response.bodyTo(Book.class));
        });
```

**Why.** WebClient-style fluency without reactive dependencies; RestTemplate is in maintenance
mode (deprecated in 7.1).

**Common mistakes.** Forgetting that `exchange()` switches the default error handling off:
`retrieve()` throws for every 4xx and 5xx, `exchange()` for none. Without the second check above, a
503 without a body reads as an empty `Optional`, so an outage looks like "this book does not exist"
(`restClientExchangeDoesNotMistakeAnOutageForAMissingBook`); expecting every error body to be a problem
detail (a gateway sends HTML or nothing: the client then reports the bare status); using `MultipartBodyBuilder` without Reactor on the classpath (use a
`MultiValueMap` of `HttpEntity` parts, see `ServletStackIntegrationTest`); expecting redirects to
be followed (the default JDK client does not).

## Path matching (`pathmatching`, 6.0 + 6.2)

**What.** `PathPatternParser` is the default and `/api/books/` no longer matches
`/api/books`. `UrlHandlerFilter` (6.2) redirects such URLs with 308:

```java
UrlHandlerFilter.trailingSlashHandler("/api/**").redirect(HttpStatus.PERMANENT_REDIRECT).build();
```

In 6.2 this redirect drops the query string: `/api/books/?limit=1` becomes `/api/books`, and the client
gets the whole list. `TrailingSlashSupport` wraps the filter to put the query back; Spring 7.1 does so
by itself.

**Why.** Implicit trailing-slash and suffix matching made URL-based security rules leaky.

**Common mistakes.** Restoring the old behaviour globally with deprecated options instead of
fixing clients or using the filter; 301/302 for POST (method may change, use 308).

## Observability (`observability`, Spring 6.0)

**What.** `ServerHttpObservationFilter` (a bean, registered via `DelegatingFilterProxy`) creates an
`http.server.requests` observation per request; `RecentRequests` is a Micrometer
`ObservationHandler` that stores the low-cardinality key values (method, URI pattern, status,
outcome), served at `/ops/requests`.

**Why.** One instrumentation point for metrics and tracing. Spring Boot wires it automatically;
this is the Boot-less version.

**Common mistakes.** Scanning a package that contains a root `@Configuration` from the web
context: the child context then has its own registry and handler and reads the wrong one (this
happened while writing the tutorial; `WebConfig` now excludes `@Configuration` classes from its
scan and the golden `observed-requests.json` guards it). Using the raw path as a tag (unbounded
cardinality). Asserting synchronously right after the HTTP call: the observation stops when the
filter returns, possibly just after the client got the response (`support.Waits`).

## Multipart with `@RequestPart` (`multipart`)

**What.** One request carries a JSON `metadata` part (validated with `@Valid`) and an `image`
file part; the container parses it (`MultipartConfigElement` in `customizeRegistration`,
`StandardServletMultipartResolver` bean).

**Common mistakes.** Forgetting the part's own `Content-Type: application/json` (the JSON
converter then cannot read it); missing multipart config on the servlet (parts are empty);
naming the resolver bean anything but `multipartResolver`.

## Fragment rendering (`fragments`, Spring 6.2)

**What.** For htmx requests (`HX-Request: true`) the controller returns several views in one
response:

```java
return FragmentsRendering.fragment("books/list").fragment("books/count").build();
```

`BookViewResolver` renders the views from text blocks (no template engine), escaping all values.

**Common mistakes.** Forgetting HTML escaping in hand-written views; mapping both methods to the
same request without the `headers` condition (ambiguous mapping).

## Testing additions (6.2)

* `MockMvcTester`: `assertThat(mvc.get().uri("/api/books/1")).hasStatusOk().bodyJson().extractingPath("$.title").isEqualTo(...)`.
* `@MockitoBean`: replaces a bean in a plain Spring test context (no Boot needed).

## Databases (`database`, `database.jdbc`, `database.jpa`)

The catalogue can keep its books in three places, picked with a Spring profile. The in-memory
map is still the default, so `make test` and `make run` need no database at all. The `jdbc` and
`jpa` profiles store the books in a real database, through Spring JDBC or through Hibernate, both
wired by hand in Java config (no Spring Boot, no `application.properties`).

| | Version |
|---|---|
| Spring JDBC / Spring ORM | 6.2.19 (same release as Spring MVC) |
| Hibernate ORM | 6.6.53.Final (`org.hibernate.orm:hibernate-core`, `jakarta.persistence`, JPA 3.1) |
| Connection pool | HikariCP 6.3.3 |
| JDBC drivers | H2 2.3.232, PostgreSQL 42.7.11, MySQL Connector/J 9.7.0, Oracle `ojdbc11` 23.7.0.25.01, SQL Server `mssql-jdbc` 12.10.2.jre11 |

These are the versions Spring Boot 3.5.16 manages, as for the rest of this module.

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
| Schema | none | `DROP` + `CREATE TABLE` per database (`Database.schemaStatements()`) | generated from the entity (`drop-and-create`) |
| New id | `AtomicLong` | identity column, read back with a `KeyHolder` | identity column, set on the entity by `persist` |
| Update | `Map.put` | `UPDATE ... WHERE id = :id` | load, change fields, commit (dirty checking) |
| Duplicate ISBN | accepted (a map has no constraint) | `DataIntegrityViolationException` (`DuplicateKeyException`) | `DataIntegrityViolationException` |
| Transactions | none | `@Transactional` | `@Transactional` |

The same query in each style:

```java
// In memory
return books.values().stream().filter(b -> b.isbn().equals(wanted)).findFirst();

// JdbcTemplate: plain SQL, named parameters, a RowMapper turns each row into a Book record.
// DataAccessUtils.optionalResult (Spring 6.1) fails if more than one row comes back.
return DataAccessUtils.optionalResult(jdbc.query(SELECT + " WHERE isbn = :isbn",
        new MapSqlParameterSource("isbn", wanted), ROW_MAPPER));

// JPA: JPQL over the entity, mapped back to the immutable Book
return entityManager.createQuery("SELECT b FROM BookEntity b WHERE b.isbn = :isbn", BookEntity.class)
        .setParameter("isbn", wanted).getResultStream().findFirst().map(BookEntity::toBook);
```

### Profiles and databases

| Setting | Values | Default |
|---|---|---|
| Spring profile (`SPRING_PROFILES_ACTIVE` or `-Dspring.profiles.active`) | `memory`, `jdbc`, `jpa` | none, which means in memory |
| `DB` (environment) or `-Ddb` | `h2`, `postgresql`, `mysql`, `oracle`, `sqlserver` | `h2` (in memory, no server) |

The in-memory bean carries `@Profile("!jdbc & !jpa")`, so it is active when no profile is set.
Everything that differs between the five databases is in one enum, `database.Database`.
`make run-main MAIN=com.tutorials.springmvc6.database.Database` prints its table:

| | H2 | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|---|
| Our namespace `t_springmvc6` is | a private in-memory database | a schema (`?currentSchema=`) | a database (`/t_springmvc6`) | a user without password, chosen per connection with `ALTER SESSION SET CURRENT_SCHEMA` | a database (`;databaseName=`) |
| Created with | nothing | `CREATE SCHEMA IF NOT EXISTS` | `CREATE DATABASE IF NOT EXISTS` | `CREATE USER IF NOT EXISTS ... NO AUTHENTICATION` | `IF DB_ID(...) IS NULL CREATE DATABASE` |
| Identity column | `GENERATED BY DEFAULT AS IDENTITY` | `GENERATED BY DEFAULT AS IDENTITY` | `AUTO_INCREMENT` | `NUMBER(19) GENERATED BY DEFAULT AS IDENTITY` | `IDENTITY(1,1)` |
| Text type | `VARCHAR(n)` | `VARCHAR(n)` | `VARCHAR(n)` | `VARCHAR2(n CHAR)` | `NVARCHAR(n)` |
| Hibernate 6.6 dialect (detected, not set) | `H2Dialect` | `PostgreSQLDialect` | `MySQLDialect` | `OracleDialect` | `SQLServerDialect` |
| Connection settings (environment, with defaults) | none | `PG_HOST`, `PG_PORT`, `PG_DATABASE`, `PG_USER`, `PG_PASSWORD` (`localhost:5432/tutorial`, tutorial/tutorial) | `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD` (`localhost:3306`, root/tutorial) | `ORACLE_HOST`, `ORACLE_PORT`, `ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD` (`localhost:1521/FREEPDB1`, system/tutorial) | `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`, `MSSQL_PASSWORD` (`localhost:1433`, sa/Tutorial_Pass1) |

The table is dropped and created again on every start, and the three seed books are inserted,
so ids always start at 1 and tests can run again and again. Only `t_springmvc6` is touched.

### Running on a database

Start a database from the repository root (`docker compose -f databases/docker-compose.yml up -d --wait postgresql`), then:

```bash
make run-main                                    # the three styles one after the other, on H2
make run-main DB=postgresql                      # the same on PostgreSQL
make run-main MAIN=com.tutorials.springmvc6.database.jdbc.JdbcBookRepository DB=mysql
make run-main MAIN=com.tutorials.springmvc6.database.jpa.JpaBookRepository DB=oracle
SPRING_PROFILES_ACTIVE=jdbc DB=sqlserver make run   # the whole web app on SQL Server
make test-db DB=postgresql                       # the "database" tests (also mysql, oracle, sqlserver, h2)
```

Each demo lists the seed books, saves a new one (id 4), reads it back, updates and deletes it,
then saves a duplicate ISBN on purpose: the database refuses it and the transaction rolls back,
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
* Text in any language: on SQL Server a `VARCHAR` column stores a `?` for every character outside its code page, without any error, so the columns are `NVARCHAR` (for Hibernate: `hibernate.use_nationalized_character_data`). On Oracle `VARCHAR2(255)` means 255 bytes, so a 200-character Russian title (400 bytes) is refused; `VARCHAR2(255 CHAR)` counts characters.
* `KeyHolder`: pass the key column name (`new String[] {"id"}`). Without it PostgreSQL returns every column of the new row and Oracle its `ROWID`. Read the key as `Number`: Oracle returns a `BigDecimal`.
* `queryForObject` throws when no row matches; `query(...).stream().findFirst()` gives an `Optional`.
* `@Transactional` only works through the Spring proxy, so calls from inside the same class are not transactional.
* Spring translates vendor errors (23505, ORA-00001, 1062, 2627) to `DataIntegrityViolationException`. For the JPA repository this needs `@Repository` plus a `PersistenceExceptionTranslationPostProcessor`.
* Hibernate 6 detects the dialect from the connection; the version-specific classes of Hibernate 5 (`MySQL8Dialect`, `Oracle12cDialect`) are gone, and setting `hibernate.dialect` only earns a deprecation warning. `RealDatabaseTest` checks which dialect was detected.
* The schema generation property is `jakarta.persistence.schema-generation.database.action` now; the `javax.` spelling is ignored.
* Spring 6.1 added `JdbcClient`, a fluent front for the same `NamedParameterJdbcTemplate`; this tutorial keeps the template so the three versions compare line by line.
* `IDENTITY` ids make Hibernate insert at once and disable insert batching; a `SEQUENCE` would batch.
* Stopping the embedded Tomcat can warn that the Oracle driver left threads running. The driver is in the web application here; in a real server put JDBC drivers in Tomcat's `lib` folder.
* Oracle stores an empty string as `NULL`.

## Tests

* **unit**: domain and records, validation, controllers with `MockMvcTester` (standalone),
  record binding, server-side `@HttpExchange`, multipart, fragments, `UrlHandlerFilter`, the
  observation handler.
* **integration**: embedded Tomcat on port 0 with the real initializer: HTTP interface clients and
  `RestClient` against it, container multipart, observation filter, 308 redirect, fragments; plus
  the full context with `@MockitoBean`.
* **regression**: golden problem documents, search, summary, fragments and observed requests;
  named pins (no trailing-slash match, suffix is part of the variable, `instance` is set,
  literal path wins, unknown parameters ignored, problem media type).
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
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
make test            # or test-unit / test-integration / test-regression
make golden          # rewrite tests/regression/golden/* after an intended change
make run             # http://localhost:8080 (Ctrl+C to stop)
make test-db DB=mysql   # the database tests on a real server (see Databases)
make run-main        # the repository demo (MAIN=... picks another class with a main)
curl localhost:8080/api/books/99                      # a problem detail
curl 'localhost:8080/api/books/search?q=bloch&sort=YEAR'
curl -H 'HX-Request: true' localhost:8080/ui/books    # two HTML fragments
```

## Upgrading from the previous major (Spring 5.3 to 6.x)

* **Java 17** and **Jakarta EE 9+** (`javax.*` to `jakarta.*`): Servlet 5.0+ containers (Tomcat
  10+), Hibernate Validator 7+/8, `jakarta.annotation`, `jakarta.inject`.
* `PathPatternParser` is the default; trailing-slash matching is off (6.0). Suffix pattern
  matching stays off and deprecated, and is removed in 7.
* `HttpStatus` became `HttpStatusCode` in many signatures (e.g. `ResponseEntity.getStatusCode()`).
* `CommonsMultipartResolver` removed (use the servlet container's multipart support).
* Error handling gained `ProblemDetail` / `ErrorResponse`; `ResponseStatusException.getStatus()`
  became `getStatusCode()`.
* 6.1: `RestClient`, built-in method validation, constructor binding improvements, `-parameters`
  required for name-less `@PathVariable`/`@RequestParam`.
* 6.2: `MockMvcTester`, `@MockitoBean`/`@TestBean`, `FragmentsRendering`, `UrlHandlerFilter`.
* Data access: `javax.persistence` becomes `jakarta.persistence`; Hibernate moves to the
  `org.hibernate.orm` group id (6.x); version-specific dialects are gone (detected instead);
  `JdbcClient` arrives in 6.1.

What changes next, in Spring 7, is listed in `../spring-mvc-7/README.md`.
