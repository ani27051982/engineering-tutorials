# Permutations (R)

File: [`permutations.R`](permutations.R) · function `permutations(items)`

## What it is
All `n!` orderings of a vector. Equal values are not merged (`c(1, 1, 2)`
gives 6 vectors).

## How it works
1. Keep `current` (positions chosen so far) and `used` (a logical vector).
2. `go()`: if `current` has `n` positions, record `items[current]`.
3. Otherwise, for each unused position in **increasing order**: mark it
   used, append it, recurse, then remove it and mark it unused (undo).
The output is the lexicographic order of the *position* sequences, so
`c(3, 1, 2)` starts with `3 1 2`, `3 2 1`, `1 3 2`.

## Complexity
| | Time | Space |
|---|---|---|
| `permutations` | O(n · n!) | O(n) recursion + O(n · n!) output |

## When to use it
Brute-force search over orderings for small n (travelling salesman for a
handful of cities, testing every arrangement, generating test cases), and as
the base of many backtracking problems.

## When not to
n! explodes (10! = 3,628,800): prune, use DP over subsets (Held-Karp), or
generate the next permutation lazily. For distinct permutations of a multiset,
skip equal values at the same depth.

## API
`permutations(items)`: list of `n!` vectors (`list(numeric(0))` for empty
input). `items` is any atomic vector (numbers or strings) or a list of
single values. `tutorial_value_error` for NA.

## Usage
```r
source("load_all.R")
permutations(c(1, 2, 3))   # 1 2 3, 1 3 2, 2 1 3, 2 3 1, 3 1 2, 3 2 1
length(permutations(1:5))  # 120
```

## Common mistakes
* Swap-based generation: also correct, but a different order.
* Sorting the input first (changes the order for unsorted input).
* Storing a reference to the live `current` vector (in R each recorded
  vector is a fresh copy, in other languages copy explicitly).

## How to run
[`permutations.R`](permutations.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/backtracking/permutations/permutations.R
```

## Related lessons
* [subsets](../subsets/README.md): the same backtracking loop, emitting at every node.
* [nqueens](../nqueens/README.md): a pruned permutation search.
