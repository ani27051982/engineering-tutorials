# Strategy (Go)

**What it is.** A family of interchangeable algorithms behind one interface.
`PricingStrategy` has three implementations (`Regular`, `Percentage`, `Bulk`)
and a `Checkout` (the context) delegates to whichever one it holds.

**When to use it.** When the same task has several rules that are chosen at
run time (pricing, sorting, compression, routing) and you want to avoid an
`if/else` chain that grows with each new rule.

## Rules (match `fixtures/regression/strategy.json`)

| Strategy | Total |
|---|---|
| regular | `unit * qty` |
| percentage `p` | `(unit*qty*(100-p) + 50) / 100` (round half up, integer cents) |
| bulk `threshold, d` | `qty >= threshold ? (unit-d)*qty : unit*qty` |

`Bulk` additionally never lets the unit price go below 0 (not exercised by the
fixture).

## Trade-offs

* Pro: each rule is small and testable on its own; swapping is one call.
* Con: callers (or configuration) must know which strategy to pick.
* Go note: a strategy can be just a function type (`func(unit, qty int) int`).
  An interface is used here because strategies carry parameters and a name.

## API

```go
type PricingStrategy interface { Total(unitCents, quantity int) int; Name() string }
type Regular struct{}
func NewPercentage(percent int) (Percentage, error)   // 0..100
func NewBulk(threshold, discountCents int) (Bulk, error)
func FromConfig(name string, params map[string]int) (PricingStrategy, error)
func NewCheckout(s PricingStrategy) *Checkout          // nil -> Regular
func (c *Checkout) SetStrategy(s PricingStrategy)      // nil -> Regular
func (c *Checkout) Quote(unitCents, quantity int) (int, error)  // ErrNegativeInput, ErrTotalTooLarge
```

## Usage

```go
pct, _ := strategy.NewPercentage(10)
c := strategy.NewCheckout(pct)
total, _ := c.Quote(1999, 3) // 5397
```

## Common mistakes

* `float64` money and `math.Round`: 0.1 is not exact in binary.
* Rounding with plain integer division (that truncates: 283.05 must be 283,
  but 0.5 must become 1).
* Off-by-one on the bulk threshold (it is inclusive).

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/strategy/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
