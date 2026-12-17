# Database per Service

Package `microservices.databaseperservice` · tests: `tests/unit/microservices/databaseperservice/`, plus the integration and regression suites. Behaviour matches `fixtures/regression/databaseperservice.json`; the exact rules are in `designpatterns/contracts/microservices_data.md`.

## How to run

`OrderService.java` has a `main` that runs this lesson on a small example and prints one line per step: the order service keeps its own orders and never reads the customer table; it reserves and releases credit through the customer service's API, which owns the credit rule. Then the shared-database anti-pattern: a second writer with a copied, outdated rule over-commits a customer.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.databaseperservice.OrderService
# or without make:
mvn -q compile && java -cp target/classes microservices.databaseperservice.OrderService
```

## Concept
Each service owns its data and other services reach it only through the owner's API, never by reading or writing its tables. `OrderService` keeps orders in its own private map and holds a reference to the customer *service*; `CustomerService` keeps customers and credit reservations in a private map that no other class can reach.

```text
OrderService --reserveCredit / releaseCredit--> CustomerService
     |                                                |
 orders (private)                          customers (private)
```

## How it works
- `placeOrder` checks its own data first (amount > 0, order id unused), then asks `CustomerService.reserveCredit`. Only if that succeeds is the order stored, so a refused order leaves nothing behind.
- Reserving exactly the available credit succeeds; one cent more throws `CreditLimitExceededException`. An unknown customer throws `UnknownCustomerException`.
- Reservations are keyed by order id and `releaseCredit` is idempotent (it returns `false` the second time), so a retried cancel cannot free credit twice.
- `SharedDatabase` and `SharedDatabaseOrderService` show what breaks with one shared store: the order service copies the credit rule as `amount <= limit`, forgets credit already reserved, and two 60.00 orders on a 100.00 limit both pass (`overCommitted` becomes true).

## When to use it
- Services are owned and deployed by different teams and must change their storage independently.
- Services need different kinds of database (documents for a catalogue, relational for payments).

## Trade-offs
| Pro | Con |
|---|---|
| Loose coupling: a schema change stays inside one service | No joins and no ACID transaction across services (use a saga, `../saga`) |
| Each service scales and fails on its own | Cross-service queries need API composition or a CQRS read model (`../cqrs`) |
| The owner enforces its invariants in one place | Some data is duplicated and other services see changes late |

Here both "databases" are maps in one process; in production they are separate database instances, or at least separate schemas with separate credentials.

## API
| Member | Meaning |
|---|---|
| `CustomerService()` | `registerCustomer(id, creditLimitCents)`, `availableCredit(id)`, `reserveCredit(customerId, orderId, amountCents)`, `releaseCredit(customerId, orderId)` → `boolean` |
| `OrderService(CustomerService)` | `placeOrder(orderId, customerId, amountCents)` → `Order`, `cancelOrder(orderId)`, `orderStatus(orderId)`, `getOrder(orderId)` → `Optional<Order>` |
| `Order`, `OrderStatus` | record `(orderId, customerId, amountCents, status)`; `PLACED`, `CANCELLED` |
| Exceptions | `UnknownCustomerException`, `CreditLimitExceededException`, `UnknownOrderException`; `IllegalArgumentException` for invalid input, `IllegalStateException` for cancelling an order that is not `PLACED` |
| `SharedDatabase`, `SharedDatabaseOrderService` | the anti-pattern, kept for comparison; `overCommitted(customerId)` |

## Usage
```java
CustomerService customers = new CustomerService();
customers.registerCustomer("c1", 10_000);
OrderService orders = new OrderService(customers);
orders.placeOrder("o1", "c1", 6_000);
assertThrows(CreditLimitExceededException.class, () -> orders.placeOrder("o2", "c1", 6_000));
orders.cancelOrder("o1");
assertEquals(10_000, customers.availableCredit("c1"));
```

## Common mistakes
- Granting another service read access to "just one table": it becomes a hidden API that can never change.
- Storing the order before the credit check succeeds.
- A non-idempotent release: a retried compensation hands out extra credit.
- Calling another service inside a local database transaction and assuming both commit together.
