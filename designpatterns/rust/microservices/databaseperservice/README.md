# Database per Service (Rust)

**Concept.** Each service owns its data; other services reach it only through
the owner's API, never by reading or writing its tables. `OrderService` keeps
orders in its own private map and holds a handle to the customer *service*;
`CustomerService` keeps customers and credit reservations in a private map
that no other module can reach.

```text
OrderService --reserve_credit / release_credit--> CustomerService
     |                                                  |
 orders (private)                            customers (private)
```

Behaviour matches `fixtures/regression/databaseperservice.json`; the exact
rules are in `designpatterns/contracts/microservices_data.md`.

* `place_order` checks its own data first (amount > 0, order id unused), then
  calls `reserve_credit`. Only if that succeeds is the order stored, so a
  refused order leaves nothing behind.
* Reserving exactly the available credit succeeds; one cent more is
  `ServiceError::CreditLimitExceeded`.
* Reservations are keyed by order id and `release_credit` is idempotent (it
  returns `Ok(false)` the second time), so a retried cancel cannot free
  credit twice.
* `SharedDatabase` + `SharedDatabaseOrderService` show what breaks with one
  shared store: the order service copies the credit rule as
  `amount <= limit`, forgets credit already reserved, and two 60.00 orders on
  a 100.00 limit both pass (`over_committed` becomes true).

`CustomerService` is a cheap, cloneable handle (`Rc<RefCell<..>>` inside) so
the order service and the caller can both hold it, the way two services hold
a network address of a third. Its methods take `&self`.

**When to use.** Services owned and deployed by different teams that must
change their storage independently, or that need different kinds of database.

## Trade-offs

* Pro: a schema change stays inside one service; each service scales and
  fails on its own; the owner enforces its invariants in one place.
* Con: no joins and no ACID transaction across services (use a saga,
  `../saga`); cross-service queries need API composition or a CQRS read model
  (`../cqrs`); some data is duplicated and seen late.
* Here both "databases" are maps in one process; in production they are
  separate database instances, or at least separate schemas with separate
  credentials.

## API

| Item | Meaning |
|---|---|
| `CustomerService::{new, register_customer, available_credit, reserve_credit, release_credit}` | the customer service (amounts are `i64` cents) |
| `OrderService::{new, place_order, cancel_order, order_status, get_order}` | the order service; `get_order` returns `Option<&Order>` |
| `Order { order_id, customer_id, amount_cents, status }`, `OrderStatus::{Placed, Cancelled}` (`as_str`) | order rows |
| `ServiceError::{UnknownCustomer, CreditLimitExceeded { .. }, UnknownOrder, InvalidArgument, InvalidState}` | errors |
| `SharedDatabase { customers, orders }`, `SharedCustomerRow`, `SharedDatabaseOrderService` | the anti-pattern, kept for comparison; `over_committed(customer_id)` |

## Usage

```rust
use designpatterns::microservices::databaseperservice::*;

let customers = CustomerService::new();
customers.register_customer("c1", 10_000)?;
let mut orders = OrderService::new(customers.clone());
orders.place_order("o1", "c1", 6_000)?;
assert!(matches!(orders.place_order("o2", "c1", 6_000), Err(ServiceError::CreditLimitExceeded { .. })));
orders.cancel_order("o1")?;
assert_eq!(customers.available_credit("c1"), Ok(10_000));
```

## Common mistakes

* Granting another service read access to "just one table": it becomes a
  hidden API that can never change.
* Storing the order before the credit check succeeds.
* A non-idempotent release: a retried compensation hands out extra credit.
* Calling another service inside a local database transaction and assuming
  both commit together.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_databaseperservice
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
