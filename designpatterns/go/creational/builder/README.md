# Builder (Go)

**What it is.** A `RequestBuilder` collects the parts of an `HTTPRequest` step
by step (method, URL, headers, query parameters, body, timeout) and `Build()`
validates them together, returning a complete immutable request or an error.

**When to use it.** Objects with a required field, many optional ones and
rules that involve several fields at once (a `GET` or `HEAD` must not have a body).
Validation in one place means no caller ever holds a half-valid object.

## Trade-offs

* Pro: readable chained calls; defaults in one place (GET, 30 s timeout).
* Pro: `Build` reports *every* problem (`errors.Join`), not just the first.
* Con: more code than a struct literal. In Go, functional options
  (`New(url, WithTimeout(5*time.Second))`) are a popular alternative; a
  builder fits better when validation spans fields.
* The fluent chain has no error returns, so errors are remembered and surfaced
  by `Build` (see `Header` with an empty name).

## API

```go
func NewRequest() *RequestBuilder
func (b *RequestBuilder) Method(m string) *RequestBuilder   // upper-cased
func (b *RequestBuilder) URL(u string) *RequestBuilder      // required
func (b *RequestBuilder) Header(name, value string) *RequestBuilder
func (b *RequestBuilder) Query(key, value string) *RequestBuilder
func (b *RequestBuilder) Body(body string) *RequestBuilder
func (b *RequestBuilder) Timeout(d time.Duration) *RequestBuilder
func (b *RequestBuilder) Build() (HTTPRequest, error)
// HTTPRequest getters: Method, URL, FullURL, Header, Headers, Body, Timeout, String
var ErrMissingURL, ErrInvalidURL, ErrInvalidMethod, ErrBodyNotAllowed,
    ErrInvalidTimeout, ErrEmptyHeaderName error
```

## Usage

```go
req, err := builder.NewRequest().
    Method("POST").
    URL("https://api.example.com/orders").
    Header("Content-Type", "application/json").
    Body(`{"sku":"A1"}`).
    Build()
if err != nil { return err }
fmt.Println(req.FullURL())
```

## Common mistakes

* Returning a pointer to the builder's internal struct from `Build`: later
  builder calls then change a request that was already validated. `Build`
  copies the maps.
* Validating in each setter only: cross-field rules (body vs method) need the
  final state.
* Exported mutable fields on the product, which undo the validation.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./creational/builder/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
