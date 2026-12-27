# Fractional knapsack (Go)

Package `tutorials/dsa/algorithms/greedy/fractionalknapsack`, file `fractional_knapsack.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/greedy/fractionalknapsack/demo
```

## What it is

A knapsack of a given capacity and items with a weight and a value, where
any **fraction** of an item may be taken (gold dust, not gold bars). Find
the largest total value.

## How it works

1. Validate: same lengths, capacity >= 0, weights > 0, values >= 0.
2. Sort the items by value/weight ratio, highest first. Compare ratios by
   cross-multiplication (`v_i * w_j` vs `v_j * w_i`) so the order is exact;
   ties keep the lower index.
3. For each item take `min(weight, room)` and add
   `value * take / weight` (a float); stop when the room is 0.

Why it is optimal: a unit of weight spent on a denser item is always worth
at least as much as one spent on a less dense item, so the densest items go
in first.

## Complexity

| | Time | Space |
|---|---|---|
| `FractionalKnapsack` | O(n log n) | O(n) |

## When to use it

Divisible goods (liquids, bandwidth, time), and as the LP-relaxation upper
bound in branch-and-bound for the 0/1 knapsack. **Not** for the 0/1
knapsack itself: greedy by ratio is wrong there; use the
[DP lesson](../../dynamicprogramming/knapsack/README.md).

## API

```go
func FractionalKnapsack(weights, values []int, capacity int) (float64, error)
// ErrLengthMismatch, ErrNegativeCapacity, ErrNonPositiveWeight, ErrNegativeValue
```

## Usage

```go
best, _ := fractionalknapsack.FractionalKnapsack([]int{10, 20, 30}, []int{60, 100, 120}, 50)
// best == 240
```

## Common mistakes

* **Integer division** of the fraction: one third of value 10 must be
  3.333..., not 3.
* **Sorting by value or by weight** instead of by ratio.
* **Comparing float ratios** for the order: cross-multiplying is exact, as
  long as the product fits. Values and weights of 4*10^9 multiply to 1.6*10^19,
  above 2^63; a wrapped product sorts the better item last. The lesson
  compares full 128-bit products (`bits.Mul64`).
* **Using this greedy for the 0/1 knapsack.**

## Related lessons

* [0/1 knapsack (DP)](../../dynamicprogramming/knapsack/README.md)
* [Activity selection](../activityselection/README.md): another greedy with an exchange argument.
