# Matrix chain multiplication (R)

File: [`matrix_chain.R`](matrix_chain.R) · function `matrix_chain(dims)`

## What it is
Matrix multiplication is associative, but the *order* changes the cost:
for shapes 10×100, 100×5, 5×50, `(A1A2)A3` needs 7,500 scalar
multiplications and `A1(A2A3)` needs 75,000. Given the dimensions, find
the cheapest parenthesisation. Matrix `Ai` (i = 1..n) has shape
`dims[i-1] × dims[i]` (0-based `dims`).

## How it works
1. `cost[i, j]` = cheapest way to multiply `Ai..Aj`; `cost[i, i] = 0`.
2. For sub-chains of length 2, 3, ..., n:
   `cost[i, j] = min over k in i..j-1 of cost[i, k] + cost[k+1, j] + d(i-1)·d(k)·d(j)`,
   the last term being the final product of an `d(i-1)×d(k)` and a
   `d(k)×d(j)` matrix.
3. **Tie-break:** scan `k` upwards and replace only on a strictly smaller
   cost, so the *smallest* optimal split is kept (`split[i, j]`).
4. Rebuild the string: `paren(i, i) = "Ai"`,
   `paren(i, j) = "(" + paren(i, k) + paren(k+1, j) + ")"`.

## Complexity
| | Time | Space |
|---|---|---|
| `matrix_chain` | O(n³) | O(n²) |

## When to use it
The textbook example of *interval DP* (problems on contiguous ranges that
split in two): optimal binary search trees, polygon triangulation, burst
balloons, merging stones, query plans that join tables in sequence.

## When not to
For very long chains O(n³) is slow; the Hu-Shing algorithm solves it in
O(n log n). For two or three matrices just compare the options by hand.

## API
`matrix_chain(dims)` returns `list(cost = <double>, parenthesization = <string>)`.
`tutorial_value_error` for fewer than 2 dimensions (no matrix), a dimension
that is not a positive whole number, or a minimum cost above 2^53 - 1 (a
double would round it).

## Usage
```r
source("load_all.R")
matrix_chain(c(40, 20, 30, 10, 30))
# $cost 26000, $parenthesization "((A1(A2A3))A4)"
matrix_chain(c(10, 20))$parenthesization   # "A1"
matrix_chain(c(10, 10, 10, 10))$parenthesization  # "(A1(A2A3))" (smallest split on a tie)
```

## Common mistakes
* Off-by-one between matrix index and `dims` index: the dimension shared at
  split `k` is `dims[k]` (0-based), `d[k + 1]` in R.
* Filling the table in the wrong order (by `i` instead of by length), so
  `cost[k+1, j]` is read before it is computed.
* Overflow in a split you do *not* want, in languages with 64-bit integers:
  for `c(1, 2^22, 2^22, 2^22)` the best order costs 2^45, but the other split
  needs 2^66 multiplications for `A2A3` alone, which wraps to 0 and looks
  cheapest. A double rounds instead of wrapping, so here that split stays
  expensive and loses.
* Using `<=` when scanning `k`: the last minimum wins and the
  parenthesisation differs from the other languages.

## How to run
[`matrix_chain.R`](matrix_chain.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/matrixchainmultiplication/matrix_chain.R
```

## Related lessons
* [strassen](../../divideandconquer/strassen/README.md): how each single
  product can be computed faster.
* [editdistance](../editdistance/README.md), [longestcommonsubsequence](../longestcommonsubsequence/README.md): other table DPs.
