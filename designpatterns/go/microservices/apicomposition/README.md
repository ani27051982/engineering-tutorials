# API Composition (Go)

Package `apicomposition` · tests: `apicomposition_test.go` (unit), `tests/integration/bff_discovery_composition_test.go`, `tests/regression/communication_test.go`.

## What it is
In a microservice system the data for one screen is owned by several services. An **API composer** (often the API gateway or a BFF) answers such a query by calling each owning service and joining the results in memory. Here `GET /orders/{order_id}` for the signed-in user is built from three downstream services:

| Part (in this order) | Call | Required |
|---|---|---|
| `user` | `GetUser(user_id)` → user (id, name) | yes |
| `order` | `GetOrder(order_id)` → order (id, user id, lines of sku, quantity, unit price in cents) | yes |
| `recommendations` | `Recommend(user_id)` → skus | no |

## How it works
- `Composer.AddPart(name, required, fetch)` registers a part; a duplicate name fails with `ErrDuplicatePart`.
- `Compose()` calls **every part exactly once**, in registration order, whatever happened to the parts before it. Only after all calls returned are failures judged. This is the semantics of a parallel fan-out, where all requests are already in flight before any answer arrives.
- If a required part failed, the composition fails with `*CompositionError` naming the **first** failed required part (`user` before `order`); optional failures no longer matter.
- An order that belongs to another user fails like an unknown order. The composer knows who is signed in; the order service only sees an order id, and ids can be guessed.
- Otherwise the result holds the values by part name (a failed optional part is absent) and the failed optional parts in part order. The endpoint `GetOrderDetails` turns that into a **partial response**: `Recommendations` is `nil` and `Errors` lists `"recommendations"`. An empty recommendation list is a success, not an error.
- `TotalCents = Σ Quantity × UnitPriceCents`, `ItemCount = Σ Quantity`; money is integer cents.

### Parallel fan-out in production
The three calls are independent (each needs only ids from the request), so a real composer starts one goroutine per part, each writing its result and error into its own slot of a slice, and waits with a `sync.WaitGroup`; latency becomes the slowest call instead of the sum. Give each call a `context.WithTimeout`. Use a plain `WaitGroup` rather than `errgroup.Group`: its `Wait` returns only the first error, and with `errgroup.WithContext` that error also cancels the other calls, so an optional failure could fail the whole request. This lesson runs the calls sequentially to stay deterministic, but keeps exactly those semantics. Errors are values: `errors.Is(err, ErrNoHealthyInstance)` and `errors.As(err, &compositionErr)` work because the package wraps its sentinels. When one call needs the result of another (for example product details for the skus of an order), it has to run in a second round.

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
| `NewComposer()`, `AddPart(name, required, fetch func() (any, error)) error`, `Compose() (Composition, error)` | generic composer |
| `Composition{Values map[string]any, Errors []PartFailure}` | failed optional parts are absent from `Values` |
| `*CompositionError{Part, Cause}` | the first failed required part; `Unwrap` returns the cause |
| `NewOrderDetailsComposer(users, orders, recs)`, `GetOrderDetails(userID, orderID) (OrderDetails, error)` | the endpoint |
| `OrderDetails{OrderID, UserName, Items, TotalCents, ItemCount, Recommendations, Errors}` | `Recommendations == nil` means the part failed; an empty non-nil slice is a success |
| `UserService`, `OrderService`, `RecommendationService` | interfaces |

## Usage
```go
type users struct{}
func (users) GetUser(id string) (apicomposition.User, error) { return apicomposition.User{ID: id, Name: "Ada"}, nil }

type orders struct{}
func (orders) GetOrder(id string) (apicomposition.Order, error) {
	return apicomposition.Order{ID: id, UserID: "u-1", Items: []apicomposition.OrderLine{{SKU: "book", Quantity: 2, UnitPriceCents: 1500}}}, nil
}

type recs struct{}
func (recs) Recommend(string) ([]string, error) { return nil, errors.New("recommendations down") }

d, err := apicomposition.NewOrderDetailsComposer(users{}, orders{}, recs{}).GetOrderDetails("u-1", "o-1")
// err == nil, d.TotalCents == 3000, d.Recommendations == nil, d.Errors == []string{"recommendations"}
```

## Common mistakes
- Joining data by the id in the URL without checking that it belongs to the signed-in user: anyone can then read every order by counting ids.
- Stopping at the first failure in a sequential loop: later parts are never called, which a parallel fan-out could not do, and the behaviour changes when you parallelise.
- A fail-fast join that turns an optional failure into a failed request.
- Answering 500 for a partial result instead of returning what you have plus an `errors` list.
- Calling a service once per item in a loop (N+1 calls) instead of one batch call.
- No timeout per call, so one slow optional service makes the whole page slow.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/apicomposition/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
