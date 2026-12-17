# Facade

Package `structural.facade` · tests: `tests/unit/structural/facade/`, plus the integration and regression suites.

## How to run

`OrderFacade.java` has a `main` that runs this lesson on a small example and prints one line per step: one `placeOrder` call reserves stock, charges the customer and ships; when a later step fails, the facade undoes the earlier ones (released stock, refund) before reporting the failure.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.facade.OrderFacade
# or without make:
mvn -q compile && java -cp target/classes structural.facade.OrderFacade
```

## Concept
Gives one simple entry point to a set of subsystems. `OrderFacade.placeOrder(...)` coordinates `Inventory` (reserve stock), `PaymentService` (charge) and `ShippingService` (ship), and undoes earlier steps in reverse order if a later one fails.

## When to use it
- Callers repeatedly perform the same multi-step sequence across several components.
- You want to give most callers a simple API while keeping the subsystems available for advanced uses.

## Trade-offs
| Pro | Con |
|---|---|
| Callers make one call instead of knowing the sequence | Can grow into a "god object" if every feature is added to it |
| Error handling and clean-up live in one place | Hides detail some callers may need (they can still use the subsystems) |

A facade simplifies; it does not forbid direct access. The saga integration test uses the same subsystems without the facade.

## API
| Member | Meaning |
|---|---|
| `Inventory` | `addStock`, `available`, `reserve` (`OutOfStockException`), `release` |
| `PaymentService` | `charge` (returns `tx-N`, `PaymentDeclinedException`), `refund` (idempotent), `declineCustomer`, `totalChargedCents` |
| `ShippingService` | `ship` (returns `TRK-N`, blank address: `IllegalArgumentException`), `shipmentCount` |
| `OrderFacade.placeOrder(customer, sku, qty, unitPriceCents, address)` | returns `OrderReceipt`; on failure throws `OrderFailedException` after compensating |

## Usage
```java
OrderFacade shop = new OrderFacade(inventory, payments, shipping);
OrderReceipt receipt = shop.placeOrder("ann", "BOOK", 2, 1500, "1 Main St");
```

## Common mistakes
- Forgetting to release stock when payment fails (the facade's main job is getting this right once).
- Undoing in the wrong order: undo the most recent step first.
- Putting business rules of the subsystems into the facade.
