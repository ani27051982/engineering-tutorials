# API Composition

Package `microservices.apicomposition` · tests: `tests/unit/microservices/apicomposition/`, plus the integration and regression suites (`apicomposition.json`).

## How to run

`OrderDetailsComposer.java` has a `main` that runs this lesson on a small example and prints one line per step: one call fetches the user, the order and the recommendations from three services and merges them into one response. When the optional recommendations fail, the response is partial and names the failed part; when a required part fails, the whole call fails.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.apicomposition.OrderDetailsComposer
# or without make:
mvn -q compile && java -cp target/classes microservices.apicomposition.OrderDetailsComposer
```

## What it is
In a microservice system the data for one screen is owned by several services. An **API composer** (often the API gateway or a BFF) answers such a query by calling each owning service and joining the results in memory. Here `GET /orders/{orderId}` for the signed-in user is built from three downstream services:

| Part (in this order) | Call | Required |
|---|---|---|
| `user` | `UserService.getUser(userId)` → `User(id, name)` | yes |
| `order` | `OrderService.getOrder(orderId)` → `Order(id, userId, items)` | yes |
| `recommendations` | `RecommendationService.recommend(userId)` → skus | no |

## How it works
- `ApiComposer.addPart(name, required, fetch)` registers a part; a duplicate name throws.
- `compose()` calls **every part exactly once**, in registration order, whatever happened to the parts before it. Only after all calls returned are failures judged. This is the semantics of a parallel fan-out, where all requests are already in flight before any answer arrives.
- If a required part failed, `compose()` throws `CompositionException` naming the **first** failed required part (`user` before `order`); optional failures no longer matter.
- An order that belongs to another user fails like an unknown order. The composer knows who is signed in; the order service only sees an order id, and ids can be guessed.
- Otherwise the result is a `Composition`: values by part name (a failed optional part is absent) and `errors`, a list of `PartFailure(part, message)` in part order. `OrderDetails` turns that into a **partial response**: `recommendations` is `null` and `errors` lists `"recommendations"`. An empty recommendation list is a success, not an error.
- `totalCents = Σ quantity × unitPriceCents`, `itemCount = Σ quantity`, money in `long` cents.

### Parallel fan-out in production
The three calls are independent (each needs only ids from the request), so a real composer starts them all at once and waits for all of them: `CompletableFuture.supplyAsync` per part, then `CompletableFuture.allOf(...)`, each with its own timeout (`orTimeout`). Latency becomes the slowest call instead of the sum. Use "wait for all, then judge" (like `allOf` plus inspecting each future), not a fail-fast join, so an optional failure never cancels the required parts. This lesson runs the calls sequentially to stay deterministic, but keeps exactly those semantics. When one call needs the result of another (for example product details for the skus in an order), it has to run in a second round.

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
| `ApiComposer addPart(name, required, Supplier<?> fetch)`, `Composition compose()` | generic composer |
| `Composition.has(part)`, `value(part, type)`, `values()`, `errors()` | composed values and optional failures |
| `CompositionException.part()` | the first failed required part |
| `OrderDetailsComposer(users, orders, recommendations)`, `getOrderDetails(userId, orderId)` | the endpoint |
| `OrderDetails(orderId, userName, items, totalCents, itemCount, recommendations, errors)` | its response; `recommendations` may be `null` |
| `UserService`, `OrderService`, `RecommendationService` | functional interfaces; throwing means the call failed |

## Usage
```java
OrderDetailsComposer composer = new OrderDetailsComposer(
        userId -> new User(userId, "Ada"),
        orderId -> new Order(orderId, "u-1", List.of(new OrderLine("book", 2, 1500))),
        userId -> { throw new IllegalStateException("recommendations down"); });
OrderDetails d = composer.getOrderDetails("u-1", "o-1");
d.totalCents();      // 3000
d.recommendations(); // null
d.errors();          // [recommendations]
```

## Common mistakes
- Joining data by the id in the URL without checking that it belongs to the signed-in user: anyone can then read every order by counting ids.
- Stopping at the first failure in a sequential loop: later parts are never called, which a parallel fan-out could not do, and the behaviour changes when you parallelise.
- A fail-fast join (`allOf` that rethrows, `Promise.all`) that turns an optional failure into a failed request.
- Answering 500 for a partial result instead of returning what you have plus an `errors` list.
- Calling a service once per item in a loop (N+1 calls) instead of one batch call.
- No timeout per call, so one slow optional service makes the whole page slow.
