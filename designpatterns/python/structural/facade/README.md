# Facade

**One simple entry point in front of several subsystems.**
`OrderFacade.place_order(sku, quantity, card, address)` reserves stock
(`Inventory`), charges the card (`PaymentGateway`) and creates a shipment
(`ShippingService`), and undoes the earlier steps if a later one fails.

## When to use

- Callers keep repeating the same multi-step sequence across subsystems.
- You want to shield callers from subsystem details and failure handling.

## Trade-offs

- Pro: callers learn one method instead of three APIs and their clean-up rules.
- Pro: the subsystems stay public, so advanced callers can still use them
  directly (the saga integration test does exactly that).
- Con: a facade can grow into a "god object"; keep it a thin coordinator.
- Con: the clean-up here is in-process and immediate. Once the subsystems are
  separate services, use a **saga** (see `microservices/saga`) instead. A
  timeout there does not tell whether the card was charged or the parcel
  booked: repeat the call with the same idempotency key, or ask, before you undo.

## API

| Member | Meaning |
|---|---|
| `Inventory(stock)` | `available(sku)`, `reserve(sku, qty)` (-> `OutOfStockError`), `release(sku, qty)` |
| `PaymentGateway(declined_cards)` | `charge(card, cents) -> payment_id` (-> `PaymentDeclinedError`), `refund(id)` (idempotent), `captured_total()` |
| `ShippingService()` | `ship(address) -> tracking` (blank -> `ShippingError`), `cancel(tracking)`, `shipments` |
| `OrderFacade(inventory, payments, shipping, prices)` | `place_order(...) -> OrderReceipt(order_id, payment_id, tracking_number, total_cents)` |

All subsystem errors derive from `OrderError`. If the refund after a failed
shipment fails too, the stock is still released and the refund's error is
raised, because the customer is still charged.

## Usage

```python
from structural.facade import Inventory, OrderFacade, PaymentGateway, ShippingService

shop = OrderFacade(Inventory({"book": 5}), PaymentGateway(), ShippingService(), prices={"book": 1250})
receipt = shop.place_order("book", 2, card="4242", address="1 Main St")
assert receipt.total_cents == 2500 and shop.inventory.available("book") == 3
```

## Common mistakes

- Forgetting clean-up on the failure path, leaving stock reserved for a
  declined payment.
- Undoing in the wrong order (release stock before refunding); undo in the
  reverse of the order you did things.
- Hiding the subsystems completely, forcing every new use case through the facade.

## How to run

The `main()` at the end of [order_facade.py](order_facade.py) is a runnable
demo (one `place_order` call, and how a failure leaves every subsystem as it
was); run it from the language folder:

```bash
cd designpatterns/python
python3 -m structural.facade.order_facade
```
