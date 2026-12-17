# Builder (R)

**What it is.** A fluent object (`HttpRequestBuilder`) that collects the parts of a
complex value step by step and validates everything at once in `build()`, returning an
immutable `http_request`.

**When to use it.** An object has many optional parts, some combinations are invalid
(a body on a GET), and you want readable construction instead of a function with ten
positional arguments.

## Trade-offs

| Pros | Cons |
|---|---|
| Readable, self-documenting construction | More code than a plain constructor |
| One place for cross-field validation | Errors surface at `build()`, not at the faulty setter |
| Product is immutable (an R list, copied on modify) | |

In R, named arguments with defaults already solve part of the problem; a builder pays
off when validation spans several fields or the object is assembled across functions.

## API

| Method | Default | Notes |
|---|---|---|
| `$method(m)` | `"GET"` | one of GET, POST, PUT, PATCH, DELETE, HEAD |
| `$url(u)` | required | must start with `http://` or `https://` |
| `$header(name, value)` | none | names stored lower-case, last write wins |
| `$query(name, value)` | none | insertion order kept |
| `$body(b)` | `NULL` | not allowed with GET or HEAD |
| `$timeout(ms)` | `30000` | positive whole number |
| `$build()` | | returns `http_request`, or stops with `invalid_request_error` |

Helpers: `request_full_url(req)` (URL plus encoded query), `print(req)`.

## Usage

```r
req <- HttpRequestBuilder$new()$
  method("POST")$url("https://api.example.com/orders")$
  header("Content-Type", "application/json")$body('{"sku":"A1"}')$timeout(5000)$
  build()
req$method   # "POST"
```

## Common mistakes

* Validating in each setter, which forbids legal intermediate states.
* Returning the builder's internal mutable state as the product (here the product is a
  copied list, so later builder calls cannot change it).
* Forgetting `invisible(self)` in setters, which breaks chaining.

## How to run

`builder.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript creational/builder/builder.R
```
