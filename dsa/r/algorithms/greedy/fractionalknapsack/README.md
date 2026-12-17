# Fractional knapsack (R)

File: [`fractional_knapsack.R`](fractional_knapsack.R) · function `fractional_knapsack(weights, values, capacity)`

## What it is
A knapsack of a given capacity and items with a weight and a value; any
*fraction* of an item may be taken (think gold dust, not gold bars).
Maximise the total value.

## How it works
1. Order the items by value per unit of weight, best first. Ratios are
   compared by cross-multiplication (`v_i·w_j` vs `v_j·w_i`), which is
   exact for whole numbers; base R's `order()` takes keys, not a comparison,
   so a small merge sort does it (equal ratios keep the lower index).
2. Take `min(weight, room left)` of each item, worth `value · taken / weight`,
   until the knapsack is full.
3. Why greedy works: swapping any amount of a lower-ratio item for the same
   weight of a higher-ratio item never lowers the total.

## Complexity
| | Time | Space |
|---|---|---|
| `fractional_knapsack` | O(n log n) | O(n) |

## When to use it
Divisible resources: filling a truck with bulk goods, splitting a budget
across investments with linear returns, LP relaxations (an upper bound for
the 0/1 knapsack in branch and bound).

## When not to
When items cannot be split, greedy by ratio can be badly wrong: use the 0/1
[knapsack](../../dynamicprogramming/knapsack/README.md) DP.

## API
`fractional_knapsack(weights, values, capacity)`: the best value as a
double (compare with a small tolerance). Empty input or capacity 0 gives 0.
`tutorial_value_error` for a length mismatch, a negative capacity, a weight
`<= 0` or a negative value.

## Usage
```r
source("load_all.R")
fractional_knapsack(c(10, 20, 30), c(60, 100, 120), 50)  # 240
fractional_knapsack(3, 10, 1)                            # 3.333333
```

## Common mistakes
* Integer division of the fraction (`10 * 1 %/% 3`): the "thirds" case must give 3.333....
* Sorting by value or by weight instead of by value/weight.
* Comparing rounded float ratios when two items have almost the same ratio.

## How to run
[`fractional_knapsack.R`](fractional_knapsack.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/greedy/fractionalknapsack/fractional_knapsack.R
```

## Related lessons
* [knapsack](../../dynamicprogramming/knapsack/README.md): the 0/1 version, where greedy fails.
* [mergesort](../../sorting/mergesort/README.md): the stable merge used for the ratio order.
