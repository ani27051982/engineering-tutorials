# Facade (Node.js)

**What it is.** One simple entry point in front of several subsystems. Here:
`OrderFacade.placeOrder()` coordinates `Inventory`, `PaymentService` and
`ShippingService`.

**When to use it.** Callers repeat the same multi-step sequence and its
error handling; you want to hide that sequence behind one call.

## Trade-offs

- **Pro:** callers cannot get the order of steps or the clean-up wrong.
- **Pro:** subsystems can change without touching callers.
- **Con:** a facade can grow into a "god object"; keep it thin.
- **Note:** the subsystems stay public. The saga lesson uses them directly.

## API

| Member | Description |
|---|---|
| `new Inventory(stock)` | `available`, `reserve` (→ `OutOfStockError`), `release` |
| `new PaymentService({ declinedCustomers })` | `charge` (→ `PaymentDeclinedError`), `refund`, `lookup` |
| `new ShippingService()` | `ship(address, sku, qty)` → tracking id |
| `new OrderFacade(inventory, payment, shipping)` | |
| `placeOrder({ customerId, sku, quantity, unitPriceCents, address })` | receipt `{ orderId, totalCents, paymentId, trackingId }` or `OrderFailedError` with `cause` |

If payment fails the stock is released; if shipping fails the payment is
refunded and the stock released, in reverse order of the steps that succeeded.
If that refund fails too, the stock is still released and `cause` is an
`AggregateError` with both errors, because the customer is still charged.

## Usage

```js
const facade = new OrderFacade(new Inventory({ A1: 5 }), new PaymentService(), new ShippingService());
facade.placeOrder({ customerId: 'c1', sku: 'A1', quantity: 2, unitPriceCents: 1250, address: '1 Main St' });
// { orderId: 'ord-1', totalCents: 2500, paymentId: 'pay-1', trackingId: 'trk-1' }
```

## Common mistakes

- Letting subsystem errors escape half-way, leaving stock reserved forever.
- Putting business rules into the facade instead of the subsystems.
- Hiding the subsystems completely when some callers legitimately need them.

## How to run

`order-facade.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/facade/order-facade.js
```
