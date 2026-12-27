# Strassen matrix multiplication (R)

File: [`strassen.R`](strassen.R) · function `strassen(a, b)`

## What it is
Matrix multiplication with **seven** half-size products instead of eight,
giving O(n^log2 7) ≈ O(n^2.81) instead of O(n³).

## How it works
1. Check both matrices (non-empty, rectangular) and `ncol(a) == nrow(b)`.
2. Pad both with zeros to `s × s`, `s` = the smallest power of two that is
   at least every dimension involved.
3. Split each into quarters and compute
   `M1 = (A11+A22)(B11+B22)`, `M2 = (A21+A22)B11`, `M3 = A11(B12−B22)`,
   `M4 = A22(B21−B11)`, `M5 = (A11+A12)B22`, `M6 = (A21−A11)(B11+B12)`,
   `M7 = (A12−A22)(B21+B22)` recursively (down to 1×1 here: no cut-over,
   so the structure stays visible).
4. `C11 = M1+M4−M5+M7`, `C12 = M3+M5`, `C21 = M2+M4`, `C22 = M1−M2+M3+M6`.
5. Cut the result back to `nrow(a) × ncol(b)`.
In R, the block additions are plain matrix `+` and `-`.

## Complexity
| | Time | Space |
|---|---|---|
| `strassen` | O(n^2.81) | O(n²) per level |
| schoolbook | O(n³) | O(n²) |

## When to use it
Large dense matrix products where the asymptotic saving beats the overhead
(real libraries switch to Strassen above a few hundred rows), and as the
example of trading multiplications for additions.

## When not to
Small matrices (the extra additions dominate), floating point where the
weaker numerical stability matters, sparse matrices. In R, `%*%` calls an
optimised BLAS and is much faster in practice.

## API
`strassen(a, b)`: the product as a numeric matrix with `nrow(a)` rows and
`ncol(b)` columns. `a` and `b` are matrices or lists of rows.
`tutorial_value_error` for an empty (`list()`, `list(list())`) or ragged
matrix, when `ncol(a) != nrow(b)`, or when an intermediate value passes
2^53 - 1 (see the last common mistake).

## Usage
```r
source("load_all.R")
strassen(rbind(c(1, 2), c(3, 4)), rbind(c(5, 6), c(7, 8)))
#      [,1] [,2]
# [1,]   19   22
# [2,]   43   50
strassen(matrix(1:6, 2), matrix(1:6, 3))   # same as matrix(1:6, 2) %*% matrix(1:6, 3)
```

## Common mistakes
* Not cutting off the padding (a 3×3 product comes back 4×4).
* A sign error in `C22 = M1 − M2 + M3 + M6`.
* Padding only to `max(nrow(a), ncol(b))` and forgetting the inner dimension.
* Expecting the exact range of the schoolbook product. `M1` multiplies two
  *sums* and the large terms cancel later, so an intermediate value can pass
  2^53 and be rounded while the true answer is small. With entries around
  6.7·10^7 a 2×2 product came out wrong by 1. The lesson checks every sum and
  product and stops instead.

## How to run
[`strassen.R`](strassen.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/divideandconquer/strassen/strassen.R
```

## Related lessons
* [matrixchainmultiplication](../../dynamicprogramming/matrixchainmultiplication/README.md): choosing the order of many products.
* Matrix data structure (datastructures/matrix): the schoolbook multiply.
