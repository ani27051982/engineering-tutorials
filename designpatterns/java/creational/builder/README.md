# Builder

Package `creational.builder` · tests: `tests/unit/creational/builder/`, plus the integration and regression suites.

## How to run

`HttpRequest.java` has a `main` that runs this lesson on a small example and prints one line per step: a full POST request built step by step, the defaults of a minimal GET, a builder reused after `build()` without changing the first request, and the validation that `build()` runs once over the whole combination.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=creational.builder.HttpRequest
# or without make:
mvn -q compile && java -cp target/classes creational.builder.HttpRequest
```

## Concept
Builds an immutable `HttpRequest` step by step: method (default GET), URL (required), headers, query parameters, body and timeout. `build()` validates the combination once and returns an object that can never be half-configured.

## When to use it
- Objects with many optional parameters, where a constructor call would be an unreadable list of `null`s.
- Objects that must be valid as a whole (rules that involve several fields, such as "no body on GET").
- Immutable objects that you still want to create fluently.

## Trade-offs
| Pro | Con |
|---|---|
| Readable, named steps | More code than a constructor |
| Cross-field validation in one place (`build()`) | Errors appear at `build()`, not at the setter that caused them |
| Result is immutable and thread-safe | The builder itself is mutable and not thread-safe |

Per-field checks (method name, timeout > 0) run in the setters so the error points at the bad call; rules involving several fields (URL present, no body on GET/HEAD) run in `build()`, because the method might be set after the body.

## API
| Member | Meaning |
|---|---|
| `HttpRequest.builder()` | new builder, GET, 30 s timeout |
| `method(String)` | GET, HEAD, POST, PUT, PATCH, DELETE (any case) |
| `url(String)`, `header(name, value)`, `queryParam(name, value)`, `body(String)`, `timeout(Duration)` | setters, chainable; header names ignore case, last write wins |
| `build()` | missing/non-http URL or body on GET/HEAD: `IllegalStateException` |
| `method()`, `url()`, `headers()`, `queryParams()`, `body()`, `timeout()`, `fullUrl()` | getters; `fullUrl()` URL-encodes the query |

## Usage
```java
HttpRequest req = HttpRequest.builder()
        .method("POST")
        .url("https://api.example.com/orders")
        .header("Content-Type", "application/json")
        .queryParam("dryRun", "true")
        .body("{\"sku\":\"A1\"}")
        .timeout(Duration.ofSeconds(5))
        .build();
```

## Common mistakes
- Exposing the builder's mutable collections to the built object (later builder calls would change it). Copy in the constructor.
- Validating only in setters: cross-field rules then depend on call order.
- Forgetting to URL-encode query values (`a b&c` must become `a+b%26c`).
