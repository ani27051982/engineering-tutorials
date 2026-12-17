# Subsets (power set) by backtracking (R)

File: [`subsets.R`](subsets.R) · function `subsets(items)`

## What it is
All `2^n` subsets of a vector, in **backtracking pre-order**:
`c(1, 2, 3)` gives `(), (1), (1 2), (1 2 3), (1 3), (2), (2 3), (3)`.
Elements keep input order; equal values are not merged.

## How it works
1. `go(start)`: first record the current subset (every node of the search
   tree is a subset, not only the leaves).
2. For each position `i = start..n`: add `items[i]`, call `go(i + 1)`,
   remove it again.
3. Starting the loop at `start` means positions only ever grow, so no subset
   is produced twice.

## Complexity
| | Time | Space |
|---|---|---|
| `subsets` | O(n · 2^n) | O(n) recursion + output |

## When to use it
Exhaustive search over choices (feature selection, small knapsacks,
combinations that meet a condition), and as a template you can prune:
stop extending a subset whose sum already exceeds a limit.

## When not to
For n beyond ~25 the output alone is too big. If you only need the subsets
in any order, the [bit-mask version](../../bitmanipulation/bitmasksubsets/README.md)
is shorter.

## API
`subsets(items)`: list of `2^n` vectors, the empty one first
(`list(numeric(0))` for empty input). `items` is any atomic vector or a list
of single values. `tutorial_value_error` for NA.

## Usage
```r
source("load_all.R")
subsets(c(1, 2, 3))
# numeric(0), 1, c(1, 2), c(1, 2, 3), c(1, 3), 2, c(2, 3), 3
```

## Common mistakes
* Emitting only at the leaves of an include/exclude tree: same subsets,
  different order.
* Appending the live `current` list instead of a copy (all entries end up equal).

## How to run
[`subsets.R`](subsets.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/backtracking/subsets/subsets.R
```

## Related lessons
* [bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md): the same power set in mask order.
* [permutations](../permutations/README.md).
