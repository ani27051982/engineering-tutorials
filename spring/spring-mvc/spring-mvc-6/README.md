# Spring MVC 6: Jakarta EE, problem details, HTTP interfaces and RestClient

Author: Animesh Kumar Dubey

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

Test counts: 38 unit, 12 integration, 17 regression (67 in total).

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
`observability`, `multipart`, `fragments`. Tests in `tests/unit`, `tests/integration`,
`tests/regression` (+ `golden/`) and `tests/support`.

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

**Common mistakes.** Leaving `type` as `about:blank` for domain errors; putting secrets in
`detail`; forgetting that without a `ResponseEntityExceptionHandler` advice, Spring MVC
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
`invalidBodyOnUpdateIsReportedByMethodValidation`). Keeping `@Validated` on the controller as well
validates twice.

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

CatalogApi api = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(RestClient.create(url)))
        .build().createClient(CatalogApi.class);                                 // client
```

**Why.** A declarative, compile-checked client (like Feign) built into Spring.

**Common mistakes.** Sharing one interface between services that evolve separately (couples
their releases); expecting `void` methods to report 404 (any 4xx/5xx throws
`RestClientResponseException`); creating a new factory per call. Spring 7 adds a registry that
creates these clients as beans (see spring-mvc-7).

## RestClient (`restclient`, Spring 6.1)

**What.** `BookRestClient` uses `retrieve().body(...)` for the happy path, `exchange(...)` to turn
404 into `Optional.empty()`, and decodes error bodies as `ProblemDetail` into a
`CatalogProblemException`.

```java
return rest.get().uri("/api/books/{id}", id)
        .exchange((request, response) -> response.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)
                ? Optional.<Book>empty() : Optional.ofNullable(response.bodyTo(Book.class)));
```

**Why.** WebClient-style fluency without reactive dependencies; RestTemplate is in maintenance
mode (deprecated in 7.1).

**Common mistakes.** Using `MultipartBodyBuilder` without Reactor on the classpath (use a
`MultiValueMap` of `HttpEntity` parts, see `ServletStackIntegrationTest`); expecting redirects to
be followed (the default JDK client does not).

## Path matching (`pathmatching`, 6.0 + 6.2)

**What.** `PathPatternParser` is the default and `/api/books/` no longer matches
`/api/books`. `UrlHandlerFilter` (6.2) redirects such URLs with 308:

```java
UrlHandlerFilter.trailingSlashHandler("/api/**").redirect(HttpStatus.PERMANENT_REDIRECT).build();
```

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

## How to run

A Spring MVC app without Boot is deployed to a servlet container, so its `main` is the small
embedded-Tomcat launcher [`tests/support/DevServer.java`](tests/support/DevServer.java); `make run` starts it.

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
make test            # or test-unit / test-integration / test-regression
make golden          # rewrite tests/regression/golden/* after an intended change
make run             # http://localhost:8080 (Ctrl+C to stop)
curl localhost:8080/api/books/99                      # a problem detail
curl 'localhost:8080/api/books/search?q=bloch&sort=YEAR'
curl -H 'HX-Request: true' localhost:8080/ui/books    # two HTML fragments
```

## Upgrading from the previous major (Spring 5.3 to 6.x)

* **Java 17** and **Jakarta EE 9+** (`javax.*` to `jakarta.*`): Servlet 5.0+ containers (Tomcat
  10+), Hibernate Validator 7+/8, `jakarta.annotation`, `jakarta.inject`.
* `PathPatternParser` is the default; trailing-slash matching is off (6.0) and suffix pattern
  matching removed from annotated controllers.
* `HttpStatus` became `HttpStatusCode` in many signatures (e.g. `ResponseEntity.getStatusCode()`).
* `CommonsMultipartResolver` removed (use the servlet container's multipart support).
* Error handling gained `ProblemDetail` / `ErrorResponse`; `ResponseStatusException.getStatus()`
  became `getStatusCode()`.
* 6.1: `RestClient`, built-in method validation, constructor binding improvements, `-parameters`
  required for name-less `@PathVariable`/`@RequestParam`.
* 6.2: `MockMvcTester`, `@MockitoBean`/`@TestBean`, `FragmentsRendering`, `UrlHandlerFilter`.

What changes next, in Spring 7, is listed in `../spring-mvc-7/README.md`.
