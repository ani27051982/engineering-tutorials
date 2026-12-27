# Spring MVC 5: Web MVC on the Java 8 baseline

Author: Animesh Kumar Dubey

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/spring--spring-mvc-spring-mvc-5.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/spring.yml)

A small book-catalogue REST API written with **plain Spring Framework 5.3 Web MVC** (no Spring
Boot). Each feature that Spring 5.x brought to (or made standard in) Web MVC lives in its own
package, with a runnable example and unit, integration and regression tests.

| | Version |
|---|---|
| Spring Framework | 5.3.39 (the last 5.x release) |
| Spring Boot | not used: the app boots through a `WebApplicationInitializer`, like a classic WAR |
| Java | 8 (Spring 5's minimum; see `.java-version`) |
| Servlet API / container | Servlet 4.0, `javax.servlet` namespace; embedded Tomcat 9.0.125 for tests and `make run` only |
| JSON | Jackson 2.17.3 (+ `jackson-datatype-jsr310`) |
| Bean Validation | Bean Validation 2.0 (`javax.validation`) with Hibernate Validator 6.2.5.Final |
| Tests | JUnit 5.11, Mockito 4.11 (last line for Java 8), AssertJ, Spring TestContext + MockMvc |

## Features

| Feature | Since | Package | Tests |
|---|---|---|---|
| Java config + `WebApplicationInitializer` (no `web.xml`), `WebMvcConfigurer` default methods | 3.1 / 5.0 | `bootstrap` | `CatalogHttpIntegrationTest`, `WebContextIntegrationTest` |
| Java 8 idioms in the model: immutable values, `Optional`, streams | 5.0 (Java 8 baseline) | `catalog` | `BookAndRepositoryTest`, `BookServiceTest` |
| `@RestController`, composed mappings, `@PathVariable` / `@RequestParam` (incl. `Optional`) / `@RequestBody`, `ResponseEntity` | 4.3 / 5.0 | `rest` | `BookControllerTest`, `CatalogHttpIntegrationTest` |
| `ResponseStatusException` | 5.0 | `rest`, `errors` | `BookControllerTest`, `BehaviourPinsTest` |
| Bean Validation 2.0 (`@NotBlank`, custom `@ValidIsbn`) with `@Valid` | 5.0 (BV 2.0) | `validation`, `rest` | `IsbnValidatorTest`, `BookControllerTest`, golden `error-validation.json` |
| `@RestControllerAdvice` with `@ExceptionHandler` | 4.3 | `errors` | `BookControllerTest`, golden `error-not-found.json` |
| Functional endpoints for Web MVC: `RouterFunction`, `HandlerFilterFunction`, `onError` | 5.2 | `functional` | `FunctionalEndpointTest`, `CatalogHttpIntegrationTest`, `BehaviourPinsTest` |
| Content negotiation (Accept header + `?format=`) and a custom generic `HttpMessageConverter` (CSV) | 5.x (path extensions off by default in 5.3) | `negotiation` | `CsvAndPathPatternTest`, `WebContextIntegrationTest`, golden `books.csv` |
| CORS: global `allowedOriginPatterns` and `@CrossOrigin` | 5.3 (`allowedOriginPatterns`) | `cors` | `WebContextIntegrationTest` |
| `PathPatternParser` for Spring MVC (opt-in) and the `{*path}` capture pattern | 5.3 | `pathpattern` | `CsvAndPathPatternTest`, golden `shelf.json` |
| Databases: `NamedParameterJdbcTemplate` and JPA with Hibernate 5.6, chosen by profile, on H2, PostgreSQL, MySQL, Oracle or SQL Server | Spring JDBC / ORM | `database` | `RepositoryContractIntegrationTest`, `DatabaseSettingsTest`, `DatabaseRegressionTest`, `RealDatabaseTest` |

Test counts: 49 unit, 55 integration, 22 regression (126 in total), plus 33 `database` tests that
run only with `make test-db DB=...`.

## The demo application

```
GET    /api/books?author=&limit=   list (JSON, or CSV with Accept: text/csv or ?format=csv)
GET    /api/books/{id}             one book (Cache-Control: max-age=60)
POST   /api/books                  create (validated), 201 + Location
PUT    /api/books/{id}             replace (validated)
DELETE /api/books/{id}             204
GET    /api/stats                  counts, open to every origin (@CrossOrigin)
GET    /api/shelves/{*path}        PathPattern capture-all demo
GET    /fn/books, /fn/books/{id}   the same reads as functional endpoints
```

Source layout:

```
src/main/java/com/tutorials/springmvc5/
  bootstrap/    BookCatalogInitializer (replaces web.xml), WebConfig (@EnableWebMvc + WebMvcConfigurer)
  catalog/      Book, BookRepository, InMemoryBookRepository, BookService, CatalogConfig (root context)
  rest/         BookController, BookRequest
  validation/   @ValidIsbn + IsbnValidator
  errors/       ApiError, GlobalExceptionHandler
  functional/   BookHandler, LimitGuard, BookRouterConfig
  negotiation/  BookCsvHttpMessageConverter, ContentNegotiationSettings
  cors/         CorsPolicy, StatsController
  pathpattern/  PathMatchingSettings, ShelfController
  database/     StorageProfiles, Database (the per-database settings), DataSourceConfig (HikariCP), RepositoryDemo
    jdbc/       JdbcConfig, JdbcBookRepository
    jpa/        JpaConfig, BookEntity, JpaBookRepository
tests/
  unit/ integration/ regression/ (+ regression/golden/) database/ support/
```

## Bootstrapping without web.xml (`bootstrap`)

**What.** `BookCatalogInitializer extends AbstractAnnotationConfigDispatcherServletInitializer`.
The servlet container finds Spring's `SpringServletContainerInitializer` (Servlet 3.0
`ServletContainerInitializer` SPI), which calls our initializer. It creates a **root context**
(`CatalogConfig`: repository and service) and a **DispatcherServlet context** (`WebConfig`:
controllers, advice, routes, MVC settings).

```java
public class BookCatalogInitializer extends AbstractAnnotationConfigDispatcherServletInitializer {
    protected Class<?>[] getRootConfigClasses()    { return new Class<?>[] {CatalogConfig.class}; }
    protected Class<?>[] getServletConfigClasses() { return new Class<?>[] {WebConfig.class}; }
    protected String[] getServletMappings()        { return new String[] {"/"}; }
}

@Configuration @EnableWebMvc @ComponentScan(basePackageClasses = {BookController.class, ...})
public class WebConfig implements WebMvcConfigurer {   // default methods: override only what you need
    public void addCorsMappings(CorsRegistry registry) { CorsPolicy.apply(registry); }
}
```

**Why.** Type-safe, refactorable configuration; no XML. Since 5.0 `WebMvcConfigurer` has Java 8
default methods, so `WebMvcConfigurerAdapter` is deprecated.

**When to use.** Any Boot-less Spring MVC application deployed as a WAR. (Spring Boot does all of
this for you.)

**Common mistakes.** Putting `@EnableWebMvc` on a class scanned by *both* contexts (two MVC
setups); scanning controllers in the root context (they then miss the MVC infrastructure);
forgetting that the root context cannot see web beans; using `extends WebMvcConfigurerAdapter`
in new code.

## Java 8 idioms in the model (`catalog`)

**What.** `Book` is immutable (final fields, `withId` returns a copy, `@JsonCreator` constructor);
`BookRepository.findById` returns `Optional<Book>`; the service filters with streams and
`orElseThrow(() -> new BookNotFoundException(id))`.

**Why.** Spring 5 made Java 8 the minimum, and its own APIs started to accept and return
`Optional`, `java.time`, functional interfaces and streams. Immutable objects are safe to share
between the request threads of a servlet container.

**One rule needs more than immutable objects.** "The ISBN must be free" is a check followed by a
save. When two requests do this at the same moment, both can see a free ISBN and both save. So
`BookService.create`, `update` and `delete` are `synchronized`. That lock ends at the JVM: with two
servers on one database, only the UNIQUE constraint can stop the second insert, and the error
handler turns the database's refusal into the same 409 (`ConcurrentCreateIntegrationTest` runs
both cases).

**When to use.** Everywhere. On Java 16+ use records instead of hand-written value classes (see
spring-mvc-6).

**Common mistakes.** `Optional` fields or `Optional` method parameters in domain classes (use it
for return values and, in Spring MVC, for optional request parameters); `optional.get()` without
a check; mutable singletons shared between requests; believing a `ConcurrentHashMap` makes "look,
then write" safe (it protects each call, not the two together).

## Annotated REST controllers and `ResponseEntity` (`rest`)

**What.** `@RestController` + `@GetMapping`/`@PostMapping`/...; `@PathVariable long id` (string
to number conversion), `@RequestParam Optional<String> author` (optional without
`required = false`), `@Valid @RequestBody BookRequest`; `ResponseEntity` for status + headers.

```java
@PostMapping
public ResponseEntity<Book> create(@Valid @RequestBody BookRequest request) {
    Book saved = service.create(request.toBook());
    URI location = ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(saved.getId()).toUri();
    return ResponseEntity.created(location).body(saved);
}

@GetMapping
public List<Book> list(@RequestParam Optional<String> author, @RequestParam(defaultValue = "20") int limit) {
    if (limit < 1 || limit > BookService.MAX_LIMIT)
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and 100");
    return service.list(author, limit);
}
```

**Why.** `ResponseStatusException` (5.0) fails with a status and reason without inventing an
exception class; `ResponseEntity` makes `201 Created` + `Location` and caching headers explicit.

**Common mistakes.** Returning `200` for a creation; building the `Location` from a hard-coded
host; compiling without `-parameters` and then omitting the names in `@PathVariable` /
`@RequestParam` (the pom enables `-parameters`).

## Validation with a custom constraint (`validation`)

**What.** `BookRequest` carries Bean Validation 2.0 annotations (`@NotBlank`, `@Size`, `@Min`,
`@Max`, `@NotNull`) and the custom `@ValidIsbn`, backed by `IsbnValidator` (ISBN-13 checksum).
`@Valid` on the controller parameter runs them; failures become `MethodArgumentNotValidException`.

```java
@Constraint(validatedBy = IsbnValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER}) @Retention(RetentionPolicy.RUNTIME)
public @interface ValidIsbn { String message() default "must be a valid ISBN-13"; ... }
```

**Why.** Declarative rules next to the data; the same validator works in MVC, in services and in
plain unit tests (`Validation.buildDefaultValidatorFactory()`).

**Common mistakes.** Forgetting `@Valid` (nothing is validated); returning `false` for `null` in a
custom validator (use `@NotNull`/`@NotBlank` for "required"); relying on the order of violations
(it is unspecified: `GlobalExceptionHandler` sorts and joins messages per field); running tests
in a non-English locale (messages are localised: surefire pins `-Duser.language=en`).

## Central error handling (`errors`)

**What.** `@RestControllerAdvice GlobalExceptionHandler` maps domain exceptions and Spring's own
(`MethodArgumentNotValidException`, `HttpMessageNotReadableException`,
`MethodArgumentTypeMismatchException`, `ResponseStatusException`, and the database's
`DataIntegrityViolationException`) to one `ApiError` JSON shape. What no handler matches (an
unknown URL, a wrong HTTP method) still gets the container's own page.

```json
{ "status": 404, "error": "Not Found", "message": "No book with id 99", "path": "/api/books/99" }
```

**Why.** Spring 5 has no standard error body for REST, so every team defines one. (Spring 6 adds
RFC 7807 `ProblemDetail`, see spring-mvc-6.)

**Common mistakes.** Not setting the content type of the error. Spring negotiates it like any other
response, so for `GET /api/books/99?format=csv` it looks for a way to write `ApiError` as CSV, finds
none, gives up on the handler, and the client gets a 500 page instead of the 404
(`errorsAreJsonEvenWhenTheClientAskedForAnotherFormat`). Leaking exception messages from parsers to
clients. Forgetting that the
advice does **not** cover functional endpoints (pinned by
`controllerAdviceDoesNotApplyToFunctionalRoutes`).

## Functional endpoints for Web MVC (`functional`, Spring 5.2)

**What.** Handlers are functions `ServerRequest -> ServerResponse`; routes are a
`RouterFunction` bean that `@EnableWebMvc` detects automatically.

```java
@Bean
public RouterFunction<ServerResponse> bookRoutes(BookHandler handler) {
    return RouterFunctions.route()
            .path("/fn/books", b -> b.GET("/{id}", handler::get).GET(handler::list))
            .filter(new LimitGuard())                       // HandlerFilterFunction around the routes
            .onError(BookNotFoundException.class, (ex, req) -> ServerResponse.status(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.APPLICATION_JSON).body(ApiError.of(HttpStatus.NOT_FOUND, ex.getMessage(), req.path())))
            .build();
}
```

**Why.** Routing as plain code: explicit, composable, no reflection, easy to unit-test (handlers
and filters are just objects, see `FunctionalEndpointTest`). Same model as WebFlux (5.0).

**When to use.** Small or dynamic APIs, teams that prefer code over annotations. Both models can
coexist (this app has both).

**Common mistakes.** Expecting `@ExceptionHandler` advice to apply (use `onError`); trying to
change headers of a built `ServerResponse` (they are read-only, build the response with them);
expecting a filter to cover only the routes declared above it (it wraps every route of the
builder, wherever it stands; put routes that must stay outside in another builder).

## Content negotiation and a custom converter (`negotiation`)

**What.** `BookCsvHttpMessageConverter` (a generic converter, so it can tell `List<Book>` from
other lists) writes `text/csv`. `ContentNegotiationSettings` enables `?format=csv|json` plus the
`Accept` header, with JSON as default.

**Why.** One controller method, several representations; formats are added without touching
controllers. Spring 5.2.4/5.3 switched off path-extension negotiation (`/books.csv`) because of
reflected-file-download risks; Spring 6 still has the deprecated switches, Spring 7 removed them.

**Common mistakes.** A plain `AbstractHttpMessageConverter<List>` that captures every list;
replacing the default converters with `configureMessageConverters` when you only wanted to add
one (use `extendMessageConverters`); relying on `.csv` URL suffixes.

## CORS (`cors`)

**What.** `CorsPolicy` registers global rules for `/api/**` with
`allowedOriginPatterns("https://*.example.org:[*]")` and `allowCredentials(true)`;
`StatsController` widens one endpoint with `@CrossOrigin(origins = "*")`.

**Why.** `allowedOriginPatterns` (5.3) allows wildcard subdomains and ports, and works with
credentials because Spring echoes the concrete origin instead of `*`.

**Common mistakes.** `allowedOrigins("*")` + `allowCredentials(true)` (rejected since 5.3);
testing CORS with a JDK HTTP client, which silently drops the `Origin` header (the tests use
MockMvc for CORS).

## PathPatternParser for Spring MVC (`pathpattern`, Spring 5.3)

**What.** `configurer.setPatternParser(new PathPatternParser())` replaces `AntPathMatcher` for
request mappings; `ShelfController` uses the PathPattern-only `{*path}` capture.

**Why.** Pre-parsed patterns match faster and on decoded segments; `{*path}` captures the rest of
the path. It was opt-in in 5.3, became the default in 6.0, and 7.0 deprecates `AntPathMatcher`
for mappings.

**Common mistakes.** Using `**` anywhere but at the end of a pattern (PathPattern rejects it;
7.0 additionally allows a leading `/**/`); assuming trailing-slash matching stays (still on in 5.3, off from 6.0: pinned by
`trailingSlashStillMatchesInSpring5`).

## Databases (`database`, `database.jdbc`, `database.jpa`)

The catalogue can keep its books in three places, picked with a Spring profile. The in-memory
map is still the default, so `make test` and `make run` need no database at all. The `jdbc` and
`jpa` profiles store the books in a real database, through Spring JDBC or through Hibernate, both
wired by hand in Java config (no Spring Boot, no `application.properties`).

| | Version |
|---|---|
| Spring JDBC / Spring ORM | 5.3.39 (same release as Spring MVC) |
| Hibernate ORM | 5.6.15.Final (`javax.persistence`, JPA 2.2; the last line before Jakarta) |
| Connection pool | HikariCP 4.0.3 (the last line that runs on Java 8) |
| JDBC drivers | H2 2.2.224, PostgreSQL 42.7.11, MySQL Connector/J 9.7.0, Oracle `ojdbc8` 23.7.0.25.01, SQL Server `mssql-jdbc` 12.10.2.jre8 |

### Three repository styles side by side

All three implement the same `BookRepository` interface, so `BookService` and the controllers do
not change. One shared test contract (`tests/support/BookRepositoryContract`) runs against all
three.

| | In memory (default) | JdbcTemplate (`jdbc`) | JPA / Hibernate (`jpa`) |
|---|---|---|---|
| Class | `catalog.InMemoryBookRepository` | `database.jdbc.JdbcBookRepository` | `database.jpa.JpaBookRepository` + `BookEntity` |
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
return books.values().stream().filter(b -> b.getIsbn().equals(wanted)).findFirst();

// JdbcTemplate: plain SQL, named parameters, a RowMapper turns each row into a Book
return jdbc.query(SELECT + " WHERE isbn = :isbn",
        new MapSqlParameterSource("isbn", wanted), ROW_MAPPER).stream().findFirst();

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
`make run-main MAIN=com.tutorials.springmvc5.database.Database` prints its table:

| | H2 | PostgreSQL | MySQL | Oracle | SQL Server |
|---|---|---|---|---|---|
| Our namespace `t_springmvc5` is | a private in-memory database | a schema (`?currentSchema=`) | a database (`/t_springmvc5`) | a user without password, chosen per connection with `ALTER SESSION SET CURRENT_SCHEMA` | a database (`;databaseName=`) |
| Created with | nothing | `CREATE SCHEMA IF NOT EXISTS` | `CREATE DATABASE IF NOT EXISTS` | `CREATE USER IF NOT EXISTS ... NO AUTHENTICATION` | `IF DB_ID(...) IS NULL CREATE DATABASE` |
| Identity column | `GENERATED BY DEFAULT AS IDENTITY` | `GENERATED BY DEFAULT AS IDENTITY` | `AUTO_INCREMENT` | `NUMBER(19) GENERATED BY DEFAULT AS IDENTITY` | `IDENTITY(1,1)` |
| Text type | `VARCHAR(n)` | `VARCHAR(n)` | `VARCHAR(n)` | `VARCHAR2(n CHAR)` | `NVARCHAR(n)` |
| Hibernate 5.6 dialect (set explicitly) | `H2Dialect` | `PostgreSQL10Dialect` | `MySQL8Dialect` | `Oracle12cDialect` | `SQLServer2012Dialect` |
| Connection settings (environment, with defaults) | none | `PG_HOST`, `PG_PORT`, `PG_DATABASE`, `PG_USER`, `PG_PASSWORD` (`localhost:5432/tutorial`, tutorial/tutorial) | `MYSQL_HOST`, `MYSQL_PORT`, `MYSQL_USER`, `MYSQL_PASSWORD` (`localhost:3306`, root/tutorial) | `ORACLE_HOST`, `ORACLE_PORT`, `ORACLE_SERVICE`, `ORACLE_USER`, `ORACLE_PASSWORD` (`localhost:1521/FREEPDB1`, system/tutorial) | `MSSQL_HOST`, `MSSQL_PORT`, `MSSQL_USER`, `MSSQL_PASSWORD` (`localhost:1433`, sa/Tutorial_Pass1) |

The table is dropped and created again on every start, and the three seed books are inserted,
so ids always start at 1 and tests can run again and again. Only `t_springmvc5` is touched.

### Running on a database

Start a database from the repository root (`docker compose -f databases/docker-compose.yml up -d --wait postgresql`), then:

```bash
make run-main                                    # the three styles one after the other, on H2
make run-main DB=postgresql                      # the same on PostgreSQL
make run-main MAIN=com.tutorials.springmvc5.database.jdbc.JdbcBookRepository DB=mysql
make run-main MAIN=com.tutorials.springmvc5.database.jpa.JpaBookRepository DB=oracle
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
* Hibernate 5.6 needs the dialect set explicitly; Hibernate 6 and later detect it.
* `IDENTITY` ids make Hibernate insert at once and disable insert batching; a `SEQUENCE` would batch.
* Stopping the embedded Tomcat can warn that the Oracle driver left threads running. The driver is in the web application here; in a real server put JDBC drivers in Tomcat's `lib` folder.
* Oracle stores an empty string as `NULL`.

## Tests

* **unit** (`tests/unit`): repository, service with Mockito, validator, controller with
  standalone MockMvc, handler and filter functions called directly, CSV converter, PathPattern.
* **integration** (`tests/integration`): `CatalogHttpIntegrationTest` starts an embedded Tomcat on
  port 0 with the real `BookCatalogInitializer` and calls it with `RestTemplate`;
  `ConcurrentCreateIntegrationTest` sends the same ISBN from eight clients at once;
  `WebContextIntegrationTest` loads both configurations with `@SpringJUnitWebConfig` and drives the
  full context with MockMvc (CORS preflights, negotiation, router detection).
* **regression** (`tests/regression`): `GoldenResponsesTest` compares real HTTP bodies with
  `tests/regression/golden/*`; `BehaviourPinsTest` pins trailing-slash matching, no suffix
  matching, JSON as default, limit boundaries, ignored client ids and functional error handling.
  `DatabaseRegressionTest` pins the demo output of the three styles, replays the HTTP golden
  files with the `jdbc` and `jpa` profiles on H2 (the bytes must not change), and checks that both
  create the same columns.
* **database** (`tests/database`, tag `database`): `RealDatabaseTest` runs the repository
  contract, the demo goldens, the HTTP goldens and a dialect check on the database named by `DB`.
  `make test` never runs it; `make test-db DB=postgresql` (or mysql, oracle, sqlserver, h2) does.
  The repository contract itself runs on all three stores (H2 for the database ones) in the
  integration suite.

## How to run

A Spring MVC app without Boot is deployed to a servlet container, so its `main` is the small
embedded-Tomcat launcher [`tests/support/DevServer.java`](tests/support/DevServer.java); `make run` starts it.

```bash
export JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64   # the JDK in .java-version
make test               # unit, then integration, then regression
make test-unit          # one suite (also test-integration, test-regression)
make golden             # rewrite tests/regression/golden/* after an intended change
make run                # embedded Tomcat on http://localhost:8080 (Ctrl+C to stop)
make test-db DB=mysql   # the database tests on a real server (see Databases)
make run-main           # the repository demo (MAIN=... picks another class with a main)
curl localhost:8080/api/books
curl 'localhost:8080/api/books?format=csv'
mvn package             # target/spring-mvc-5-1.0.0.war for any Servlet 4.0 container
```

## Upgrading from the previous major (Spring 4.x to 5.x)

* **Java 8 minimum** (Java 9-11 supported later in 5.x); Servlet 3.1+ and Jackson 2.9+ required.
* `WebMvcConfigurerAdapter` deprecated: implement `WebMvcConfigurer` directly (default methods).
* New: functional endpoints (WebFlux in 5.0, Web MVC in 5.2), `ResponseStatusException`,
  Bean Validation 2.0, JUnit 5 support (`SpringExtension`, `@SpringJUnitWebConfig`), Kotlin
  extensions, `@Nullable`/`@NonNull` annotations in `org.springframework.lang`.
* 5.3: `PathPatternParser` for MVC, `allowedOriginPatterns`, path-extension content negotiation
  and suffix pattern matching off by default.
* Removed: Portlet MVC, Velocity, JasperReports, Tiles 2, Guava cache support.

What changes next, in Spring 6, is listed in the README of `../spring-mvc-6`.
