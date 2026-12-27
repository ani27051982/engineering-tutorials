# API Composition (Node.js)

Module `microservices/apicomposition/api-composition.js` · tests: `tests/unit/apicomposition.test.js`, `tests/integration/bff-discovery-composition.test.js`, `tests/regression/apicomposition.test.js`.

## What it is
In a microservice system the data for one screen is owned by several services. An **API composer** (often the API gateway or a BFF) answers such a query by calling each owning service and joining the results in memory. Here `GET /orders/{order_id}` for the signed-in user is built from three downstream services:

| Part (in this order) | Call | Required |
|---|---|---|
| `user` | `getUser(user_id)` → user (id, name) | yes |
| `order` | `getOrder(order_id)` → order (id, user id, lines of sku, quantity, unit price in cents) | yes |
| `recommendations` | `recommend(user_id)` → skus | no |

## How it works
- `ApiComposer.addPart(name, required, fetch)` registers a part; a duplicate name fails with `Error`.
- `compose()` calls **every part exactly once**, in registration order, whatever happened to the parts before it. Only after all calls returned are failures judged. This is the semantics of a parallel fan-out, where all requests are already in flight before any answer arrives.
- If a required part failed, the composition fails with `CompositionError` (a rejection) naming the **first** failed required part (`user` before `order`); optional failures no longer matter.
- An order that belongs to another user fails like an unknown order. The composer knows who is signed in; the order service only sees an order id, and ids can be guessed.
- Otherwise the result holds the values by part name (a failed optional part is absent) and the failed optional parts in part order. The endpoint `getOrderDetails` turns that into a **partial response**: `recommendations` is `null` and `errors` lists `"recommendations"`. An empty recommendation list is a success, not an error.
- `totalCents = Σ quantity × unitPriceCents`, `itemCount = Σ quantity`; money is integer cents.

### Parallel fan-out in production
Unlike the other languages, the Node.js composer really is concurrent: `compose()` starts every `fetch` at once and waits with `Promise.allSettled`, so the latency is the slowest call, not the sum. `allSettled` (not `Promise.all`) is the point: `Promise.all` rejects on the first failure, so an optional part could fail the whole request and the required/optional judgement would depend on timing. Each `fetch` is wrapped in an `async` function, so even a synchronous throw becomes a rejection instead of stopping the parts after it from starting. In production add a timeout per call (`AbortSignal.timeout(ms)` passed to `fetch`). When one call needs the result of another (for example product details for the skus of an order), it has to run in a second round.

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
| `new ApiComposer().addPart(name, required, fetch)` | chains; `fetch` may return a value or a promise |
| `await compose()` | `{values: Map, errors: [{part, message}]}`; rejects with `CompositionError` |
| `CompositionError#part`, `#cause` | the first failed required part |
| `new OrderDetailsComposer(users, orders, recommendations)`, `await getOrderDetails(userId, orderId)` | the endpoint |
| order details | `{orderId, userName, items, totalCents, itemCount, recommendations, errors}`; `recommendations` may be `null` |

## Usage
```js
import { OrderDetailsComposer } from './api-composition.js';

const composer = new OrderDetailsComposer(
  { getUser: async (id) => ({ id, name: 'Ada' }) },
  { getOrder: async (id) => ({ id, userId: 'u-1', items: [{ sku: 'book', quantity: 2, unitPriceCents: 1500 }] }) },
  { recommend: async () => { throw new Error('recommendations down'); } },
);
const details = await composer.getOrderDetails('u-1', 'o-1');
// details.totalCents === 3000, details.recommendations === null, details.errors = ['recommendations']
```

## Common mistakes
- Joining data by the id in the URL without checking that it belongs to the signed-in user: anyone can then read every order by counting ids.
- Stopping at the first failure in a sequential loop: later parts are never called, which a parallel fan-out could not do, and the behaviour changes when you parallelise.
- A fail-fast join that turns an optional failure into a failed request.
- Answering 500 for a partial result instead of returning what you have plus an `errors` list.
- Calling a service once per item in a loop (N+1 calls) instead of one batch call.
- No timeout per call, so one slow optional service makes the whole page slow.

## How to run

`api-composition.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/apicomposition/api-composition.js
```
