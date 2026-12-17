# Database per Service

**Each service owns its data. Other services reach it only through the
owner's API, never by reading or writing its tables.**

```text
OrderService --reserve_credit / release_credit--> CustomerService
     |                                                  |
 orders store (private)                     customers store (private)
```

Behaviour matches `fixtures/regression/databaseperservice.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## The problem it solves

If the order service reads the customer table to check credit, it depends on
that table's schema and has to copy the rules that keep it correct. The
customer team can no longer change its storage, and the copied rule drifts
without anyone noticing: `SharedDatabaseOrderService` checks
`amount <= limit`, forgets the credit already reserved and over-commits a
customer (two 60.00 orders on a 100.00 limit both pass).

## How it works

- `CustomerService` keeps customers in a private store. Its public API is
  `register_customer`, `available_credit`, `reserve_credit(customer, order,
  amount)` and `release_credit(customer, order)`.
- `OrderService` keeps orders in its own private store and holds a reference
  to the customer *service*, never to its data.
- `place_order` checks its own data first (amount > 0, order id not used),
  then asks the customer service to reserve credit. Only if that succeeds is
  the order stored, so a refused order leaves nothing behind.
- Reserving exactly the available credit succeeds; one cent more raises
  `CreditLimitExceededError`. An unknown customer raises
  `UnknownCustomerError`.
- Reservations are keyed by order id and `release_credit` is idempotent (it
  returns false the second time), so a retried cancel cannot free credit
  twice. `cancel_order` releases the credit and marks the order `CANCELLED`.

## When to use

- Services are owned and deployed by different teams and must change their
  storage independently.
- Services need different kinds of database (a document store for the
  catalogue, a relational database for payments).

## Trade-offs

- Pro: loose coupling, independent schema changes and scaling, and one
  database failing does not take every service down.
- Con: no joins and no ACID transaction across services. A business operation
  that spans services needs a saga (`../saga`), and a query across services
  needs API composition or a CQRS read model (`../cqrs`).
- Con: some data is duplicated (the order keeps the customer id) and other
  services see changes with a delay.
- Here both "databases" are in-memory maps in one process; in production they
  are separate database instances, or at least separate schemas with separate
  credentials.

## API

| Member | Meaning |
|---|---|
| `CustomerService()` | `register_customer(customer_id, credit_limit_cents)`, `available_credit(customer_id) -> int`, `reserve_credit(customer_id, order_id, amount_cents)`, `release_credit(customer_id, order_id) -> bool` |
| `OrderService(customers)` | `place_order(order_id, customer_id, amount_cents) -> Order`, `cancel_order(order_id)`, `order_status(order_id) -> OrderStatus`, `get_order(order_id) -> Order \| None` |
| `Order`, `OrderStatus` | Frozen dataclass `(order_id, customer_id, amount_cents, status)`; `PLACED`, `CANCELLED` (a `StrEnum`) |
| Errors | `UnknownCustomerError`, `CreditLimitExceededError`, `UnknownOrderError`; `ValueError` for invalid input or a cancel that is not allowed |
| `SharedDatabase`, `SharedDatabaseOrderService` | The anti-pattern, kept for comparison: `over_committed(customer_id) -> bool` |

## Usage

```python
import pytest
from microservices.databaseperservice import CreditLimitExceededError, CustomerService, OrderService

customers = CustomerService()
customers.register_customer("c1", 10_000)
orders = OrderService(customers)
orders.place_order("o1", "c1", 6_000)
with pytest.raises(CreditLimitExceededError):
    orders.place_order("o2", "c1", 6_000)
assert orders.get_order("o2") is None
orders.cancel_order("o1")
assert customers.available_credit("c1") == 10_000
```

## Common mistakes

- Granting another service read access to "just one table": it becomes a
  hidden API that can never change.
- Storing the order before the credit check succeeds (a placed order with no
  credit behind it).
- A non-idempotent release: a retried compensation gives the customer extra
  credit.
- Calling another service inside a local database transaction and assuming
  both commit together. They do not.

## How to run

The `main()` at the end of [services.py](services.py) is a runnable demo (the
order service reaches customer credit only through the customer service's API);
run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.databaseperservice.services
```
