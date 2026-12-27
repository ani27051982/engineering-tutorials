# Strategy (Rust)

**Concept.** A family of interchangeable algorithms behind one trait. A
`Checkout` holds a `Box<dyn PricingStrategy>` and can swap it at run time.

Rules (integer cents, from `fixtures/regression/strategy.json`):

| Strategy | Price |
|---|---|
| `regular` | `unit * qty` |
| `percentage` | `(unit * qty * (100 - percent) + 50) / 100` (round half up) |
| `bulk` | `(unit - discount_cents) * qty` if `qty >= threshold`, else `unit * qty` |

**When to use.** Several ways to do one job, selected by configuration or
context (pricing, sorting, compression, routing).

## Trade-offs

* Pro: each rule is small and testable alone; new rules need no change to `Checkout`.
* Con: one type per rule; callers must know which rule to pick (the
  `strategy_from_config` factory handles that).
* Rust: for a fixed set an `enum` + `match` works too; a plain closure
  `Fn(u64, u64) -> u64` is the lightest strategy of all.

## API

| Item | Meaning |
|---|---|
| `trait PricingStrategy { name(), price_cents(unit, qty) }` | strategy interface; panics when the total does not fit in a `u64` |
| `line_total(unit, qty)` | the checked multiplication the strategies share |
| `RegularPricing`, `PercentageDiscount::new(p)?`, `BulkDiscount::new(threshold, discount)` | strategies |
| `strategy_from_config(name, &BTreeMap<String, u64>)` | build from config, `StrategyError` on bad input |
| `Checkout::{new, set_strategy, strategy_name, total}` | context |

## Usage

```rust
use designpatterns::behavioral::strategy::*;

let mut checkout = Checkout::new(Box::new(RegularPricing));
assert_eq!(checkout.total(1999, 3), 5997);
checkout.set_strategy(Box::new(PercentageDiscount::new(10)?));
assert_eq!(checkout.total(1999, 3), 5397);
```

## Common mistakes

* Floats for money, or rounding with truncation (`333 * 0.85 = 283.05` must become 283, `0.5` must become 1).
* A discount larger than the unit price producing a negative (here: `saturating_sub`, the item becomes free).
* Re-implementing the `if strategy == ...` switch inside the context.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_strategy
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
