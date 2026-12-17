# Builder (Node.js)

**What it is.** A separate object that assembles a complex, immutable object
step by step and validates it once at the end. Here: `HttpRequestBuilder`
builds an `HttpRequest`.

**When to use it.** Many optional parts, rules that involve several parts at
once ("a GET must not have a body"), or a result that should be immutable once
built.

## Trade-offs

- **Pro:** readable call sites (`.method('POST').url(...).timeout(5000)`).
- **Pro:** cross-field validation in one `build()`; the product is frozen.
- **Con:** more code than an options object. In JavaScript,
  `new HttpRequest({ url, method })` with defaults is often enough: use a
  builder when validation or step-by-step assembly earns its keep.

## API

| Method | Notes |
|---|---|
| `method(name)` | default `GET`; stored upper-case |
| `url(value)` | required; absolute `http`/`https` URL |
| `header(name, value)` | names stored lower-case; last write wins |
| `query(name, value)` | repeated names kept, order preserved |
| `body(value)` | not allowed with `GET` or `HEAD` |
| `timeout(ms)` | positive integer, default `30000` |
| `build()` | `HttpRequest` or `RequestValidationError` |
| `request.fullUrl()` | URL with the encoded query string |

## Usage

```js
import { HttpRequestBuilder } from './http-request-builder.js';

const req = new HttpRequestBuilder()
  .method('POST')
  .url('https://api.example.com/orders')
  .header('Content-Type', 'application/json')
  .query('dryRun', 'true')
  .body('{"sku":"A1"}')
  .timeout(5000)
  .build();
req.fullUrl(); // 'https://api.example.com/orders?dryRun=true'
```

## Common mistakes

- Validating in each setter: order of calls then matters
  (`.body()` before `.method('POST')` would fail).
- Handing the builder's internal objects to the product, so reusing the
  builder changes requests that were already built (see the regression test).
- Freezing only the top level of the product.

## How to run

`http-request-builder.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node creational/builder/http-request-builder.js
```
