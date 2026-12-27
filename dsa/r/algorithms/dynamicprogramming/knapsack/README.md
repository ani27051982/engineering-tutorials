# 0/1 knapsack (R)

File: [`knapsack.R`](knapsack.R) · function `knapsack(weights, values, capacity)`

## What it is
Choose a subset of items, each **at most once**, with total weight at most
`capacity` and the largest total value.

## How it works
1. `dp[c]` = best value with capacity `c` using the items seen so far; all 0 at the start.
2. For each item (weight `w`, value `v`), walk the capacity **downwards**
   from `capacity` to `w`: `dp[c] = max(dp[c], dp[c - w] + v)`.
   Walking down means `dp[c - w]` still describes the items *before* this
   one, so the item is used at most once.
3. The answer is `dp[capacity]`.

## Complexity
O(n · capacity) time, O(capacity) space. (Pseudo-polynomial: it depends on
the numeric value of the capacity, not on its number of digits.)

## When to use it
Budget allocation, choosing projects or cargo under a limit, and as the
model for any "take it or leave it" DP.

## API
`knapsack(weights, values, capacity)`: best total value. `weights` and
`values` must have the same length, and the best total must be at most
2^53 - 1 (`tutorial_value_error` otherwise).

## Usage
```r
source("load_all.R")
knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7)   # 9 (weights 3 + 4)
knapsack(c(2), c(3), 10)                    # 3, not 15: one copy only
```

## Common mistakes
* Walking the capacity upwards: each item can then be taken many times
  (that is the unbounded knapsack).
* Greedy by value/weight ratio: correct only for the fractional knapsack.
* Integer arithmetic for the totals: in R `2000000000L + 2000000000L` is `NA`
  with a warning, and in most other languages it wraps to a wrong number. The
  table here is `numeric` (double), exact up to 2^53.
* Allocating a 2-D table when one row is enough.

## How to run
[`knapsack.R`](knapsack.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/knapsack/knapsack.R
```
