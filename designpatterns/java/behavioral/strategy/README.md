# Strategy

Package `behavioral.strategy` · tests: `tests/unit/behavioral/strategy/`, plus the integration and regression suites.

## How to run

`Checkout.java` has a `main` that runs this lesson on a small example and prints one line per step: one `Checkout` prices the same cart with the regular, percentage and bulk strategies, swapped at run time, then builds a strategy from a name and parameters (as a config file would). Invalid inputs are rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.strategy.Checkout
# or without make:
mvn -q compile && java -cp target/classes behavioral.strategy.Checkout
```

## Concept
Encapsulates interchangeable algorithms behind one interface and lets the context (`Checkout`) switch between them at run time. Three pricing strategies, matching `strategy.json`: `RegularPricing`, `PercentageDiscount`, `BulkDiscount`.

## When to use it
- Several ways of doing the same thing selected by configuration or user choice (pricing rules, sort orders, compression).
- Replacing a growing `if/else` on a "type" field.

## Trade-offs
| Pro | Con |
|---|---|
| New algorithm = new class, no edits to the context | Callers must know which strategy to pick |
| Each algorithm testable in isolation | More classes; for one-liners a lambda is enough (`PricingStrategy` is a functional interface) |

Money is integer cents. Percentage rounding is half up with integer maths only: `(base * (100 - p) + 50) / 100`. Bulk: `quantity >= threshold ? (unit - discount) * quantity : unit * quantity`, with the discounted unit price floored at 0.

## API
| Member | Meaning |
|---|---|
| `PricingStrategy.totalCents(unitPriceCents, quantity)` | negative inputs: `IllegalArgumentException`; a total that does not fit in a `long`: `ArithmeticException` |
| `RegularPricing()`, `PercentageDiscount(percent 0..100)`, `BulkDiscount(threshold >= 1, discountCents >= 0)` | strategies |
| `PricingStrategies.fromName(name, params)` | `regular`, `percentage {percent}`, `bulk {threshold, discount_cents}` |
| `Checkout(strategy)`, `setStrategy`, `total(unit, qty)` | the context |

## Usage
```java
Checkout checkout = new Checkout(new RegularPricing());
checkout.setStrategy(new PercentageDiscount(10)); // Black Friday
long cents = checkout.total(1999, 3); // 5397
```

## Common mistakes
- `double` money: `0.1 + 0.2 != 0.3`.
- Rounding with `(int) (x * 0.85)`, which truncates instead of rounding.
- Strategies that reach back into the context's internals, which couples them again.
