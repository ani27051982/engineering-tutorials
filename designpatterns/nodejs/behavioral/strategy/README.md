# Strategy (Node.js)

**What it is.** A family of interchangeable algorithms behind one interface,
chosen at run time. Here: `RegularPricing`, `PercentagePricing` and
`BulkPricing`, each with `price(unitPriceCents, quantity)`, used by a
`PriceCalculator` context.

**When to use it.** Several ways to do one thing, picked by configuration or
per customer, and a growing `switch` that keeps getting new branches.

## Trade-offs

- **Pro:** each rule is small and testable alone; new rules are new classes.
- **Pro:** swap behaviour at run time (`calculator.setStrategy(...)`).
- **Con:** more types; for two fixed rules a function parameter may be enough.
  In JavaScript a strategy can simply be a function; classes are used here to
  carry validated parameters and to match the other languages.

## Rules (match `fixtures/regression/strategy.json`)

| Strategy | Price |
|---|---|
| `regular` | `unit * qty` |
| `percentage` (`percent` 0..100) | `floor((unit * qty * (100 - percent) + 50) / 100)`: round half up |
| `bulk` (`threshold`, `discount_cents`) | `qty >= threshold ? (unit - discount) * qty : unit * qty` (unit price clamped at 0) |

All money is integer cents. Invalid inputs throw `RangeError`, and so does a
total above about 2^53 / 100 cents: a `number` could no longer hold every cent of it.

## API

`createPricingStrategy(name, params)` (→ `UnknownStrategyError`),
`strategy.price(unitCents, qty)`, `new PriceCalculator(strategy)`,
`setStrategy`, `total(lines)`.

## Usage

```js
const calc = new PriceCalculator(createPricingStrategy('percentage', { percent: 10 }));
calc.total([{ unitPriceCents: 1999, quantity: 3 }]); // 5397
```

## Common mistakes

- Floating-point money: 30 % off 45 cents is 31.5, but `45 * 0.7` is
  `31.499999999999996`, which rounds down to 31.
- `Math.round` on negative or `.5` values behaving differently across
  languages; integer arithmetic avoids the question.
- Strategies that reach back into the context's internals.

## How to run

`pricing-strategy.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/strategy/pricing-strategy.js
```
