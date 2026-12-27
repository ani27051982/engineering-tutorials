# API Composition

Package `microservices.apicomposition` (`api_composition.py`) · tests: `tests/unit/test_apicomposition.py`, `tests/integration/test_bff_discovery_composition.py`, `tests/regression/test_fixture_apicomposition.py`.

## What it is
In a microservice system the data for one screen is owned by several services. An **API composer** (often the API gateway or a BFF) answers such a query by calling each owning service and joining the results in memory. Here `GET /orders/{order_id}` for the signed-in user is built from three downstream services:

| Part (in this order) | Call | Required |
|---|---|---|
| `user` | `get_user(user_id)` → user (id, name) | yes |
| `order` | `get_order(order_id)` → order (id, user id, lines of sku, quantity, unit price in cents) | yes |
| `recommendations` | `recommend(user_id)` → skus | no |

## How it works
- `ApiComposer.add_part(name, required, fetch)` registers a part; a duplicate name fails with `ValueError`.
- `compose()` calls **every part exactly once**, in registration order, whatever happened to the parts before it. Only after all calls returned are failures judged. This is the semantics of a parallel fan-out, where all requests are already in flight before any answer arrives.
- If a required part failed, the composition fails with `CompositionError` naming the **first** failed required part (`user` before `order`); optional failures no longer matter.
- An order that belongs to another user fails like an unknown order. The composer knows who is signed in; the order service only sees an order id, and ids can be guessed.
- Otherwise the result holds the values by part name (a failed optional part is absent) and the failed optional parts in part order. The endpoint `get_order_details` turns that into a **partial response**: `recommendations` is `None` and `errors` lists `"recommendations"`. An empty recommendation list is a success, not an error.
- `total_cents = Σ quantity × unit_price_cents`, `item_count = Σ quantity`; money is integer cents.

### Parallel fan-out in production
The three calls are independent (each needs only ids from the request), so a real composer starts them all at once: `asyncio.gather(..., return_exceptions=True)` for async clients, or a `concurrent.futures.ThreadPoolExecutor` with one `submit` per part, then wait for every future. Each call gets its own timeout (`asyncio.wait_for`, `future.result(timeout=...)`). `return_exceptions=True` matters: plain `gather` raises on the first failure and an optional part could fail the whole request. When one call needs the result of another (for example product details for the skus of an order), it has to run in a second round.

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
| `ApiComposer().add_part(name, required, fetch) -> ApiComposer`, `compose() -> Composition` | generic composer; `add_part` chains |
| `Composition(values, errors)` | values by part name; `errors` is a list of `PartFailure(part, message)` |
| `CompositionError.part`, `.cause` | the first failed required part and its exception |
| `OrderDetailsComposer(users, orders, recommendations)`, `get_order_details(user_id, order_id)` | the endpoint |
| `OrderDetails(order_id, user_name, items, total_cents, item_count, recommendations, errors)` | frozen dataclass; `recommendations` may be `None` |
| `UserService`, `OrderService`, `RecommendationService` | `typing.Protocol`s; raising means the call failed |

## Usage
```python
from microservices.apicomposition import Order, OrderDetailsComposer, OrderLine, User

class Users:
    def get_user(self, user_id: str) -> User:
        return User(user_id, "Ada")

class Orders:
    def get_order(self, order_id: str) -> Order:
        return Order(order_id, "u-1", [OrderLine("book", 2, 1500)])

class Recommendations:
    def recommend(self, user_id: str) -> list[str]:
        raise TimeoutError("recommendations down")

details = OrderDetailsComposer(Users(), Orders(), Recommendations()).get_order_details("u-1", "o-1")
assert details.total_cents == 3000
assert details.recommendations is None and details.errors == ["recommendations"]
```

## Common mistakes
- Joining data by the id in the URL without checking that it belongs to the signed-in user: anyone can then read every order by counting ids.
- Stopping at the first failure in a sequential loop: later parts are never called, which a parallel fan-out could not do, and the behaviour changes when you parallelise.
- A fail-fast join that turns an optional failure into a failed request.
- Answering 500 for a partial result instead of returning what you have plus an `errors` list.
- Calling a service once per item in a loop (N+1 calls) instead of one batch call.
- No timeout per call, so one slow optional service makes the whole page slow.

## How to run

The `main()` at the end of [api_composition.py](api_composition.py) is a
runnable demo (compose order details from three services; an optional part may
fail, a required one may not); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.apicomposition.api_composition
```
