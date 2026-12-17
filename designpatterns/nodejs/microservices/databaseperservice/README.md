# Database per Service (Node.js)

**What it is.** Each service owns its data; other services reach it only
through the owner's API, never by reading or writing its tables.
`OrderService` keeps orders in a private field and holds a reference to the
customer *service*; `CustomerService` keeps customers and credit reservations
in a private field (`#customers`) that no other code can reach.

```text
OrderService --reserveCredit / releaseCredit--> CustomerService
     |                                                |
 #orders (private)                          #customers (private)
```

Behaviour matches `fixtures/regression/databaseperservice.json`; the exact
rules are in `designpatterns/contracts/microservices_data.md`.

**How it works.** `placeOrder` checks its own data first (amount > 0, order
id unused), then asks `customers.reserveCredit`. Only if that succeeds is the
order stored, so a refused order leaves nothing behind. Reserving exactly the
available credit succeeds; one cent more throws `CreditLimitExceededError`.
Reservations are keyed by order id and `releaseCredit` is idempotent (it
returns `false` the second time), so a retried cancel cannot free credit twice.
`SharedDatabase` / `SharedDatabaseOrderService` show what breaks with one
shared store: the order service copies the rule as `amount <= limit`, forgets
credit already reserved, and two 60.00 orders on a 100.00 limit both pass.

**When to use it.** Services are owned by different teams and must change
their storage independently, or need different kinds of database.

## Trade-offs

- **Pro:** loose coupling; schema changes, scaling and failures stay inside one service.
- **Pro:** the owner enforces its invariants in one place.
- **Con:** no joins and no ACID transaction across services; spanning
  operations need a saga (`../saga`), cross-service queries need API
  composition or a CQRS read model (`../cqrs`).
- **Con:** some data is duplicated and other services see changes late.
- Here both "databases" are maps in one process; in production they are
  separate database instances or at least separate schemas and credentials.

## API

| Member | Description |
|---|---|
| `new CustomerService()` | `registerCustomer(id, creditLimitCents)`, `availableCredit(id)`, `reserveCredit(customerId, orderId, amountCents)`, `releaseCredit(customerId, orderId)` → boolean |
| `new OrderService(customers)` | `placeOrder(orderId, customerId, amountCents)` → frozen order, `cancelOrder(orderId)`, `orderStatus(orderId)`, `getOrder(orderId)` → order or `undefined` |
| `OrderStatus` | `PLACED`, `CANCELLED` |
| Errors | `UnknownCustomerError`, `CreditLimitExceededError`, `UnknownOrderError`; `RangeError` for invalid input; `Error` when cancelling an order that is not `PLACED` |
| `SharedDatabase`, `SharedDatabaseOrderService` | the anti-pattern, kept for comparison; `overCommitted(customerId)` |

## Usage

```js
const customers = new CustomerService();
customers.registerCustomer('c1', 10000);
const orders = new OrderService(customers);
orders.placeOrder('o1', 'c1', 6000);
assert.throws(() => orders.placeOrder('o2', 'c1', 6000), CreditLimitExceededError);
orders.cancelOrder('o1');
customers.availableCredit('c1'); // 10000
```

## Common mistakes

- Granting another service read access to "just one table": it becomes a hidden API that can never change.
- Storing the order before the credit check succeeds.
- A non-idempotent release: a retried compensation hands out extra credit.
- Calling another service inside a local database transaction and assuming both commit together.

## How to run

`database-per-service.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/databaseperservice/database-per-service.js
```
