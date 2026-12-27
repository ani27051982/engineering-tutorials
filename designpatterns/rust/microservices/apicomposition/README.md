# API Composition (Rust)

Module `microservices::apicomposition` · tests: inline `#[cfg(test)]`, `tests/integration/bff_discovery_composition.rs`, `tests/regression/communication_fixtures.rs` and `communication_bugs.rs`.

## What it is
In a microservice system the data for one screen is owned by several services. An **API composer** (often the API gateway or a BFF) answers such a query by calling each owning service and joining the results in memory. Here `GET /orders/{order_id}` for the signed-in user is built from three downstream services:

| Part (in this order) | Call | Required |
|---|---|---|
| `user` | `get_user(user_id)` → user (id, name) | yes |
| `order` | `get_order(order_id)` → order (id, user id, lines of sku, quantity, unit price in cents) | yes |
| `recommendations` | `recommend(user_id)` → skus | no |

## How it works
- `ApiComposer.add_part(name, required, fetch)` registers a part; a duplicate name fails with `CompositionError::DuplicatePart`.
- `compose()` calls **every part exactly once**, in registration order, whatever happened to the parts before it. Only after all calls returned are failures judged. This is the semantics of a parallel fan-out, where all requests are already in flight before any answer arrives.
- If a required part failed, the composition fails with `CompositionError::RequiredPartFailed` naming the **first** failed required part (`user` before `order`); optional failures no longer matter.
- An order that belongs to another user fails like an unknown order. The composer knows who is signed in; the order service only sees an order id, and ids can be guessed.
- Otherwise the result holds the values by part name (a failed optional part is absent) and the failed optional parts in part order. The endpoint `get_order_details` turns that into a **partial response**: `recommendations` is `None` and `errors` lists `"recommendations"`. An empty recommendation list is a success, not an error.
- `total_cents = Σ quantity × unit_price_cents`, `item_count = Σ quantity`; money is integer cents.

### Parallel fan-out in production
The three calls are independent (each needs only ids from the request), so a real composer starts them all at once: `std::thread::scope` with one spawned thread per part, or, in async code, `join!`/`join_all` over the futures, each wrapped in a timeout. Collect every `Result` and only then judge them; `try_join!` stops at the first error and would let an optional failure fail the whole request. This lesson runs the calls sequentially to stay deterministic (and dependency-free), but keeps exactly those semantics. Parts return different types, so the generic `ApiComposer` stores values as `Box<dyn Any>` and `Composition::take::<T>` reads them back. When one call needs the result of another (for example product details for the skus of an order), it has to run in a second round.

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
| `ApiComposer::new()`, `add_part(name, required, fetch) -> Result<&mut Self, CompositionError>` | `fetch: FnOnce() -> Result<T, String>`; chains with `?` |
| `compose(self) -> Result<Composition, CompositionError>` | consumes the composer |
| `Composition::has(part)`, `take::<T>(part) -> Option<T>`, `errors: Vec<PartFailure>` | typed access to `Box<dyn Any>` values |
| `CompositionError::{RequiredPartFailed { part, message }, DuplicatePart(name)}`, `part()` | errors |
| `OrderDetailsComposer::new(Box<dyn UserService>, Box<dyn OrderService>, Box<dyn RecommendationService>)`, `get_order_details(user_id, order_id)` | the endpoint; closures `Fn(&str) -> CallResult<T>` implement the service traits |
| `OrderDetails { order_id, user_name, items, total_cents, item_count, recommendations: Option<Vec<String>>, errors }` | `None` means the optional part failed |

## Usage
```rust
use designpatterns::microservices::apicomposition::*;

let composer = OrderDetailsComposer::new(
    Box::new(|id: &str| -> CallResult<User> { Ok(User { id: id.into(), name: "Ada".into() }) }),
    Box::new(|id: &str| -> CallResult<Order> {
        Ok(Order { id: id.into(), user_id: "u-1".into(),
                   items: vec![OrderLine { sku: "book".into(), quantity: 2, unit_price_cents: 1500 }] })
    }),
    Box::new(|_: &str| -> CallResult<Vec<String>> { Err("recommendations down".into()) }),
);
let d = composer.get_order_details("u-1", "o-1").unwrap();
assert_eq!((d.total_cents, d.recommendations, d.errors), (3000, None, vec!["recommendations".to_string()]));
```

## Common mistakes
- Joining data by the id in the URL without checking that it belongs to the signed-in user: anyone can then read every order by counting ids.
- Stopping at the first failure in a sequential loop: later parts are never called, which a parallel fan-out could not do, and the behaviour changes when you parallelise.
- A fail-fast join that turns an optional failure into a failed request.
- Answering 500 for a partial result instead of returning what you have plus an `errors` list.
- Calling a service once per item in a loop (N+1 calls) instead of one batch call.
- No timeout per call, so one slow optional service makes the whole page slow.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_apicomposition
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
