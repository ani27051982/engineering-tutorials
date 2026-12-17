# Builder (Rust)

**Concept.** Build a complex value step by step with named methods, then
validate everything once in `build()`. Here: an `HttpRequest` with a
required URL and optional method, headers, query parameters, body and timeout.

**When to use.** Many optional fields, rules that span several fields, or a
value that should be immutable once built.

## Trade-offs

* Pro: readable call sites, defaults in one place, impossible to obtain an
  invalid `HttpRequest` (only `build()` creates one).
* Con: more code than a struct literal; validation errors happen at run time.
* Rust idiom: setters take `self` by value and return `Self`, so a chain
  moves the builder without cloning; `build` returns `Result`, never panics.

## API

| Item | Meaning |
|---|---|
| `HttpRequest::builder()` / `HttpRequestBuilder::new()` | start (method GET, timeout 30 s) |
| `.method(Method)` `.url(..)` `.header(k, v)` `.query(k, v)` `.body(..)` `.timeout(Duration)` | steps |
| `.build() -> Result<HttpRequest, BuildError>` | validate and finish |
| `BuildError::{MissingUrl, InvalidUrl, BodyNotAllowed, ZeroTimeout}` | why it failed |
| `HttpRequest::{method, url, headers, header, query, body, timeout, full_url}` | read-only accessors |

## Usage

```rust
use designpatterns::creational::builder::{HttpRequest, Method};

let req = HttpRequest::builder()
    .method(Method::Post)
    .url("https://api.example.com/orders")
    .header("Content-Type", "application/json")
    .body(r#"{"sku":"A1"}"#)
    .build()?;
```

## Common mistakes

* Validating in each setter: cross-field rules (body vs. method) then depend on call order.
* Letting `build()` panic on bad input instead of returning `Err`.
* Making the built type mutable, so it can become invalid after `build()`.
* Forgetting to percent-encode query values (`full_url` here deliberately does not).

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example creational_builder
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
