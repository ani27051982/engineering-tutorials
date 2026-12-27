# Strategy (R)

**What it is.** A family of interchangeable algorithms behind one signature, chosen at run
time. Pricing strategies have the signature `function(unit_price_cents, quantity) -> cents`:
`regular_pricing()`, `percentage_pricing(percent)` and `bulk_pricing(threshold, discount_cents)`.

**When to use it.** Several variants of one calculation, selected by configuration or
by the customer, where an ever-growing `if/else` would otherwise appear.

**R notes.** Functions are first-class values in R, so a strategy is just a closure; no
class hierarchy is needed. Constructors validate (and therefore evaluate) their
parameters immediately, which avoids R's lazy-promise bug when strategies are built in a
loop.

## Trade-offs

| Pros | Cons |
|---|---|
| Add a rule without touching callers | Callers or config must know which strategy to pick |
| Each rule is small and testable on its own | Many tiny functions for trivial variations |

## Rules (match `fixtures/regression/strategy.json`)

* regular: `unit * qty`
* percentage: `(base * (100 - p) + 50) %/% 100`, i.e. round half up in whole cents
  (R's `round()` uses banker's rounding, so it is not used)
* bulk: if `qty >= threshold` every unit costs `unit - discount_cents` (floored at 0)

Totals are whole numbers stored as doubles, which avoids 32-bit integer overflow. A total
above about 2^53 / 100 cents is an `invalid_price_error`: a double could no longer hold every
cent of it.

## API

| Function | Purpose |
|---|---|
| `regular_pricing()`, `percentage_pricing(percent)`, `bulk_pricing(threshold, discount_cents)` | Strategy constructors |
| `make_pricing_strategy(name, params)` | Build by name; unknown → `unknown_strategy_error` |
| `price_line_item(strategy, unit_price_cents, quantity)` | The context |

Invalid inputs stop with `invalid_price_error`.

## Usage

```r
price_line_item(percentage_pricing(10), 1999, 3)        # 5397
price_line_item(bulk_pricing(10, 100), 1000, 10)        # 9000
```

## Common mistakes

* Floating-point money (`19.99 * 3`).
* `round()` for money in R: `round(2.5)` is 2.
* Creating closures in a loop without evaluating their parameters (lazy evaluation).

## How to run

`strategy.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/strategy/strategy.R
```
