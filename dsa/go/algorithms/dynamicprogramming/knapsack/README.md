# 0/1 knapsack (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/knapsack`, file `knapsack.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/knapsack/demo
```

## What it is

Each item has a weight and a value and can be taken **at most once**. Choose
items with total weight <= capacity and maximum total value.

## How it works

1. Validate: same number of weights and values, no negative capacity or
   weight.
2. `dp[c]` = best value with capacity `c` using the items seen so far; start
   with all zeros (no items).
3. For each item `(w, v)`: for `c = capacity` **down to** `w`,
   `dp[c] = max(dp[c], dp[c-w] + v)` (skip the item, or take it).
4. Return `dp[capacity]`.

Running `c` downwards means `dp[c-w]` still describes the item set *before*
this item, so the item is used at most once.

## Complexity

O(len(weights) * capacity) time, O(capacity) space. This is
"pseudo-polynomial": it grows with the numeric value of `capacity`, not its
number of digits.

## When to use it

Budget allocation, choosing projects or cargo under a limit, subset-sum
style questions. For divisible items, the greedy fractional knapsack is
optimal instead (see `greedy`).

## API

```go
var ErrNegativeInput, ErrLengthMismatch, ErrOverflow error
func Knapsack(weights, values []int, capacity int) (int, error)
```

## Usage

```go
best, _ := knapsack.Knapsack([]int{1, 3, 4}, []int{15, 20, 30}, 4) // 35
```

## Common mistakes

* **Inner loop running upwards** with a 1-D table: an item can then be used
  several times, which solves the *unbounded* knapsack.
* **Greedy by value/weight ratio**: optimal only for the fractional version.
* **32-bit totals**: two items worth 2*10^9 each give 4*10^9, which wraps in
  32 bits, and `max` then quietly prefers a smaller total. Go's `int` is 64
  bits on 64-bit platforms; a total above `math.MaxInt` returns `ErrOverflow`.
* **Huge capacities**: the table has `capacity + 1` entries.
