# Facade (R)

**What it is.** One simple entry point over several subsystems. `OrderFacade$place_order()`
reserves stock (`Inventory`), charges the card (`PaymentGateway`) and creates a shipment
(`ShippingService`) in the right order, and undoes earlier steps if a later one fails.

**When to use it.** Callers keep repeating the same multi-step choreography over a set of
classes, or you want to shield callers from a complex or changing subsystem.

## Trade-offs

| Pros | Cons |
|---|---|
| Callers learn one method instead of three APIs | Can become a "god object" if it absorbs every use case |
| Ordering and rollback rules live in one place | Hides subsystem features that some callers need (they can still use subsystems directly) |

Business failures (out of stock, card declined, shipping down) are *expected outcomes*,
so the facade returns `status = "REJECTED"` with a `reason` after rolling back. Invalid
arguments are programming errors and `stop()`. Any other error from a subsystem is rolled
back the same way and then raised again. If the refund itself fails, the stock is still
released and the error names both failures, because the customer is still charged.

## API

| Name | Purpose |
|---|---|
| `Inventory$new(stock)`: `available()`, `reserve()`, `release()` | Stock; shortage → `out_of_stock_error` |
| `PaymentGateway$new(declined_customers)`: `charge()`, `refund()`, `payment()`, `set_declined()` | Payments; decline → `payment_declined_error` |
| `ShippingService$new(online)`: `ship()`, `cancel()`, `shipment_count()`, `set_online()` | Shipping; outage → `shipping_error` |
| `OrderFacade$new(inv, pay, ship)$place_order(customer, sku, qty, unit_price_cents, address)` | Returns `list(status, order_id, payment_id, tracking_id)` or `list(status = "REJECTED", order_id, reason)` |

## Usage

```r
facade <- OrderFacade$new(Inventory$new(list(BOOK = 5)), PaymentGateway$new(), ShippingService$new())
facade$place_order("alice", "BOOK", 2, 1500, "1 Main St")$status  # "PLACED"
```

## Common mistakes

* Forgetting to roll back earlier steps (stock stays reserved after a declined card).
* Exposing subsystem errors raw, so callers must know every subsystem anyway.
* Making the subsystems private to the facade only; other code may legitimately need them.

## How to run

`facade.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/facade/facade.R
```
