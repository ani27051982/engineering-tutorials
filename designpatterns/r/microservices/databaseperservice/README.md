# Database per Service (R)

**What it is.** Each service owns its data; other services reach it only through the
owner's API, never by reading or writing its tables. `OrderService` keeps orders in a
private field and holds a reference to the customer *service*; `CustomerService` keeps
customers and credit reservations in a private field that no other code can reach.

```text
OrderService --reserve_credit / release_credit--> CustomerService
     |                                                  |
 orders (private)                            customers (private)
```

Behaviour matches `fixtures/regression/databaseperservice.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## How it works

* `place_order()` checks its own data first (amount > 0, order id unused), then calls
  `reserve_credit()`. Only if that succeeds is the order stored, so a refused order leaves
  nothing behind.
* Reserving exactly the available credit succeeds; one cent more signals
  `credit_limit_exceeded_error` (with `customer_id`, `requested`, `available` fields).
* Reservations are keyed by order id and `release_credit()` is idempotent (it returns
  `FALSE` the second time), so a retried cancel cannot free credit twice.
* `SharedDatabase` + `SharedDatabaseOrderService` show what breaks with one shared store:
  the order service copies the credit rule as `amount <= limit`, forgets credit already
  reserved, and two 60.00 orders on a 100.00 limit both pass (`over_committed()` is TRUE).

## Trade-offs

| Pros | Cons |
|---|---|
| A schema change stays inside one service | No joins or ACID transaction across services (use a saga, `../saga`) |
| Each service scales and fails on its own | Cross-service queries need API composition or a CQRS read model (`../cqrs`) |
| The owner enforces its invariants in one place | Some data is duplicated and seen late |

Here both "databases" are lists in one R process; in production they are separate
database instances, or at least separate schemas with separate credentials.

## API

| Name | Purpose |
|---|---|
| `CustomerService$new()`: `register_customer(id, credit_limit_cents)`, `available_credit(id)`, `reserve_credit(customer_id, order_id, amount_cents)`, `release_credit(customer_id, order_id)` | Customer service |
| `OrderService$new(customers)`: `place_order(order_id, customer_id, amount_cents)`, `cancel_order(order_id)`, `order_status(order_id)`, `get_order(order_id)` | Order service; orders are `list(order_id, customer_id, amount_cents, status)`, status `"PLACED"` / `"CANCELLED"` |
| Conditions (all also `service_error`) | `unknown_customer_error`, `credit_limit_exceeded_error`, `unknown_order_error`, `invalid_argument_error`, `invalid_state_error` |
| `SharedDatabase$new()` (`customers`, `orders`, `over_committed()`), `SharedDatabaseOrderService$new(db)` | The anti-pattern, kept for comparison |

## Usage

```r
customers <- CustomerService$new()
customers$register_customer("c1", 10000)
orders <- OrderService$new(customers)
orders$place_order("o1", "c1", 6000)
tryCatch(orders$place_order("o2", "c1", 6000),
         credit_limit_exceeded_error = function(e) message(conditionMessage(e)))
orders$cancel_order("o1")
customers$available_credit("c1") # 10000
```

## Common mistakes

* Granting another service read access to "just one table": it becomes a hidden API that
  can never change.
* Storing the order before the credit check succeeds.
* A non-idempotent release: a retried compensation hands out extra credit.
* Calling another service inside a local transaction and assuming both commit together.

## How to run

`databaseperservice.R` ends with a demo that exercises this lesson and prints each step;
it sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed
as a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/databaseperservice/databaseperservice.R
```
