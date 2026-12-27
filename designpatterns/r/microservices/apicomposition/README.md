# API Composition (R)

File `microservices/apicomposition/apicomposition.R` · tests: `tests/unit/test-apicomposition.R`, `tests/integration/test-bff-discovery-composition.R`, `tests/regression/test-fixture-apicomposition.R`.

## What it is
In a microservice system the data for one screen is owned by several services. An **API composer** (often the API gateway or a BFF) answers such a query by calling each owning service and joining the results in memory. Here `GET /orders/{order_id}` for the signed-in user is built from three downstream services:

| Part (in this order) | Call | Required |
|---|---|---|
| `user` | `get_user(user_id)` → user (id, name) | yes |
| `order` | `get_order(order_id)` → order (id, user id, lines of sku, quantity, unit price in cents) | yes |
| `recommendations` | `recommend(user_id)` → skus | no |

## How it works
- `ApiComposer.add_part(name, required, fetch)` registers a part; a duplicate name fails with `duplicate_part_error`.
- `compose()` calls **every part exactly once**, in registration order, whatever happened to the parts before it. Only after all calls returned are failures judged. This is the semantics of a parallel fan-out, where all requests are already in flight before any answer arrives.
- If a required part failed, the composition fails with `composition_error` (field `part`) naming the **first** failed required part (`user` before `order`); optional failures no longer matter.
- An order that belongs to another user fails like an unknown order. The composer knows who is signed in; the order service only sees an order id, and ids can be guessed.
- Otherwise the result holds the values by part name (a failed optional part is absent) and the failed optional parts in part order. The endpoint `get_order_details` turns that into a **partial response**: `recommendations` is `NULL` and `errors` lists `"recommendations"`. An empty recommendation list is a success, not an error.
- `total_cents = Σ quantity × unit_price_cents`, `item_count = Σ quantity`; money is integer cents.

### Parallel fan-out in production
The three calls are independent (each needs only ids from the request), so a real composer starts them all at once, for example one `parallel::mcparallel()` job per part collected with `mccollect()`, or one `future::future()` per part and `value()` on each, with a timeout per call; latency becomes the slowest call instead of the sum. Collect every outcome (`tryCatch` inside each job) before judging, so an optional failure cannot fail the whole request. This lesson runs the calls sequentially (base R, no extra packages) but keeps exactly those semantics. Errors are conditions with classes, so callers use `tryCatch(..., composition_error = ...)`. When one call needs the result of another (for example product details for the skus of an order), it has to run in a second round.

## When to use it
- A query needs data from a few services and must be fresh.
- The join is small (one order, one user), so doing it in memory is cheap.
- For large joins or heavy queries, prefer a dedicated read model (CQRS) fed by events.

## Trade-offs
| Pro | Con |
|---|---|
| Simple; no data is copied between services | Latency is at least the slowest call (the sum if done sequentially) |
| Always returns current data | Availability multiplies: every required part must be up |
| Optional parts degrade gracefully into a partial response | In-memory joins of big result sets are slow and memory hungry; no cross-service consistency |

## API
| Member | Meaning |
|---|---|
| `ApiComposer$new()`, `$add_part(name, required, fetch)` | `fetch` is `function()`; an error is a failure |
| `$compose()` | `list(values = named list, errors = list of list(part, message))` |
| condition `composition_error` | field `part`: the first failed required part |
| `OrderDetailsComposer$new(users, orders, recommendations)`, `$get_order_details(user_id, order_id)` | services are anything with `get_user`, `get_order`, `recommend` members |
| order details | `list(order_id, user_name, items, total_cents, item_count, recommendations, errors)`; `recommendations` is `NULL` when that part failed |

## Usage
```r
composer <- OrderDetailsComposer$new(
  users = list(get_user = function(id) list(id = id, name = "Ada")),
  orders = list(get_order = function(id) list(id = id, user_id = "u-1",
    items = list(list(sku = "book", quantity = 2L, unit_price_cents = 1500L)))),
  recommendations = list(recommend = function(id) stop("recommendations down"))
)
d <- composer$get_order_details("u-1", "o-1")
d$total_cents     # 3000
d$recommendations # NULL
d$errors          # "recommendations"
```

## Common mistakes
- Joining data by the id in the URL without checking that it belongs to the signed-in user: anyone can then read every order by counting ids.
- Stopping at the first failure in a sequential loop: later parts are never called, which a parallel fan-out could not do, and the behaviour changes when you parallelise.
- A fail-fast join that turns an optional failure into a failed request.
- Answering 500 for a partial result instead of returning what you have plus an `errors` list.
- Calling a service once per item in a loop (N+1 calls) instead of one batch call.
- No timeout per call, so one slow optional service makes the whole page slow.

## How to run

`apicomposition.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/apicomposition/apicomposition.R
```
