# Builder

**Assemble a complex, immutable object step by step, validating once at the end.**
`HttpRequestBuilder` collects method, URL, headers, query parameters, body and
timeout through chained calls; `build()` checks the combination and returns a
frozen `HttpRequest`.

## When to use

- An object has many optional parts and a long constructor would be unreadable.
- Some rules involve several fields together ("no body on GET") and belong in
  one validation step, not in each setter.
- You want the finished object immutable.

## Trade-offs

- Pro: readable call sites; validation in one place; immutable result.
- Pro: the builder is reusable (`build()` copies its state).
- Con: more code than a dataclass with defaults. In Python, keyword arguments
  with defaults cover many simple cases; a builder pays off when construction
  is incremental or cross-field rules matter.

## API

| Member | Meaning |
|---|---|
| `HttpRequestBuilder()` | Starts with method `GET`, no URL, timeout `DEFAULT_TIMEOUT_MS` (30 000) |
| `.method(m)` `.url(u)` `.header(k, v)` `.query_param(k, v)` `.body(b)` `.timeout_ms(ms)` | Setters; each returns the builder. Header names ignore case, last write wins |
| `.build()` | Returns `HttpRequest`, or raises `RequestBuildError` (a `ValueError`) |
| `HttpRequest.full_url()` | URL plus URL-encoded query string |

`build()` rejects: missing URL, non-http(s) URL, unknown method, a body on
GET/HEAD, timeout <= 0.

## Usage

```python
from creational.builder import HttpRequestBuilder

request = (
    HttpRequestBuilder()
    .method("POST")
    .url("https://api.example.com/orders")
    .header("Content-Type", "application/json")
    .body('{"sku": "book"}')
    .timeout_ms(2_000)
    .build()
)
assert request.method == "POST" and request.timeout_ms == 2000
```

## Common mistakes

- Validating in each setter: `.body("x").method("POST")` would fail on `body`
  just because of call order.
- Handing the builder's own dict to the product: building again later then
  changes requests that were already built (see the bug regression test).
- Returning a mutable product: a "validated" request can be broken afterwards.

## How to run

The `main()` at the end of [http_request.py](http_request.py) is a runnable
demo (build requests step by step, reuse the builder, and see validation fail);
run it from the language folder:

```bash
cd designpatterns/python
python3 -m creational.builder.http_request
```
