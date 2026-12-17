# Facade (Rust)

**Concept.** One simple entry point over several subsystems.
`OrderFacade::place_order` reserves stock (`Inventory`), charges the customer
(`Payment`) and books a shipment (`Shipping`), and undoes earlier steps if a
later one fails.

**When to use.** A common workflow needs several components in a fixed order
with clean-up rules, and most callers should not have to know them.

## Trade-offs

* Pro: callers write one call; ordering and clean-up are in one place.
* Con: a facade can grow into a "god object"; it covers the common path, so
  unusual flows still need the subsystems (which stay public here, see the
  saga integration test).
* The clean-up inside `place_order` is a tiny local saga; the
  `microservices/saga` module makes the same idea explicit and reusable.

## API

| Item | Meaning |
|---|---|
| `Inventory::{new, restock, available, reserve, release}` | stock subsystem |
| `Payment::{new, set_balance, balance, charge, refund}` | payment subsystem (refunds cannot be doubled) |
| `Shipping::{new, ship, shipment_count}` | carrier subsystem (`TRK-0001`, ...) |
| `OrderFacade::new(inventory, payment, shipping)` | the facade |
| `place_order(customer, sku, qty, unit_price_cents, address) -> Result<OrderReceipt, OrderError>` | all-or-nothing order |
| `inventory()`, `inventory_mut()`, `payment()`, `payment_mut()`, `shipping()` | access to the parts |

## Usage

```rust
use designpatterns::structural::facade::*;

let mut shop = OrderFacade::new(Inventory::new(), Payment::new(), Shipping::new());
shop.inventory_mut().restock("BOOK", 5);
shop.payment_mut().set_balance("ann", 10_000);
let receipt = shop.place_order("ann", "BOOK", 2, 1_500, "1 Main St")?;
assert_eq!(receipt.tracking_number, "TRK-0001");
```

## Common mistakes

* Forgetting the clean-up path: stock stays reserved after a declined card.
* Hiding the subsystems completely, so advanced callers have to bypass the facade with hacks.
* Putting business rules that belong to a subsystem into the facade.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example structural_facade
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
