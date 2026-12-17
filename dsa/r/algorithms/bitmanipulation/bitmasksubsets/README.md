# Subsets by bit mask (R)

File: [`bitmask_subsets.R`](bitmask_subsets.R) · function `bitmask_subsets(items)`

## What it is
All `2^n` subsets of a vector, by counting: the numbers `0 .. 2^n − 1` in
binary are exactly the n-bit membership masks. `c(1, 2, 3)` gives
`(), (1), (2), (1 2), (3), (1 3), (2 3), (1 2 3)`.

## How it works
For `mask = 0, 1, ..., 2^n − 1`, the subset holds `items[i]` for every set
bit `i` (bit 0 = first item), in index order. In R one vectorised
`bitwAnd(mask, bit) != 0` picks the items of a mask. At most 20 items
(2^20 ≈ one million subsets), checked before generating anything.

## Complexity
| | Time | Space |
|---|---|---|
| `bitmask_subsets` | O(n · 2^n) | O(n · 2^n) output |

## When to use it
Brute force over small sets (n ≤ 20), DP over subsets (travelling salesman
`dp[mask][last]`), representing a set of flags as one integer.

## When not to
When you want to prune whole branches (skip every superset of a bad subset),
[backtracking subsets](../../backtracking/subsets/README.md) is the better shape.

## API
`bitmask_subsets(items)`: list of `2^n` vectors in mask order, the empty one
first. `items` is any atomic vector or a list of single values.
`tutorial_value_error` for more than 20 items or NA.

## Usage
```r
source("load_all.R")
bitmask_subsets(c(1, 2, 3))
# numeric(0), 1, 2, c(1, 2), 3, c(1, 3), c(2, 3), c(1, 2, 3)
```

## Common mistakes
* Reading bit `n − 1 − i` for `items[i]` (reversed element order).
* Looping `mask < 2^n − 1`: the full set is dropped.

## How to run
[`bitmask_subsets.R`](bitmask_subsets.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/bitmanipulation/bitmasksubsets/bitmask_subsets.R
```

## Related lessons
* [subsets](../../backtracking/subsets/README.md): the same power set in backtracking order.
* [countsetbits](../countsetbits/README.md): the size of the subset for a mask.
