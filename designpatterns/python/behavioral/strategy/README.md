# Strategy

**Put each variant of an algorithm in its own object and swap them at run time.**
`Checkout` delegates pricing to a `PricingStrategy`: `RegularPricing`,
`PercentageDiscount(percent)` or `BulkDiscount(threshold, discount_cents)`.

Results match `fixtures/regression/strategy.json` exactly.

## When to use

- Several interchangeable ways to do one thing (pricing, sorting, routing,
  compression) chosen by configuration or at run time.
- A growing `if promo == ...` chain that every new promotion has to edit.

## Trade-offs

- Pro: each rule is small and testable on its own; new rules need no change
  to `Checkout`.
- Con: callers must know which strategy to pick (here `create_strategy` maps
  names from configuration to objects).
- Python note: a strategy can simply be a function. Classes are used here
  because the discounts carry parameters and validation.

## The rounding rule

Money is integer cents. A percentage discount is computed as

```text
(base * (100 - percent) + 50) // 100     # multiply, then divide rounding half up
```

so 15% off 333 cents is `(333 * 85 + 50) // 100 = 283`, with no float error.

## API

| Member | Meaning |
|---|---|
| `PricingStrategy` | Protocol: `price(unit_cents, quantity) -> int` |
| `RegularPricing()` | `unit * qty` |
| `PercentageDiscount(percent)` | 0..100, rounding half up; otherwise `ValueError` |
| `BulkDiscount(threshold, discount_cents)` | From `threshold` items, each costs `discount_cents` less (floored at 0) |
| `create_strategy(name, params)` | `"regular"`, `"percentage"`, `"bulk"` |
| `Checkout(strategy)` | `total(unit, qty)`, `set_strategy(s)` |

Negative prices or quantities raise `ValueError`.

## Usage

```python
from behavioral.strategy import BulkDiscount, Checkout, RegularPricing

checkout = Checkout(RegularPricing())
assert checkout.total(1000, 10) == 10000
checkout.set_strategy(BulkDiscount(threshold=10, discount_cents=100))
assert checkout.total(1000, 10) == 9000
```

## Common mistakes

- Using floats: 30 % off 45 cents is 31.5, but `45 * 0.7` is
  `31.499999999999996` and rounds down to 31. Python's `round()` also rounds
  half to *even*, not half up.
- Off-by-one on the threshold (`>` instead of `>=`); the fixture has a case
  exactly at the threshold.
- Letting the context inspect the strategy's type (`if isinstance(s, Bulk)`),
  which defeats the pattern.

## How to run

The `main()` at the end of [pricing.py](pricing.py) is a runnable demo (one
`Checkout` priced with three strategies swapped at run time); run it from the
language folder:

```bash
cd designpatterns/python
python3 -m behavioral.strategy.pricing
```
