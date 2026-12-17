# Matrix operations (R)

File: [`matrix.R`](matrix.R) · functions `matrix_add`, `matrix_multiply`,
`matrix_transpose`, `matrix_rotate_clockwise`, `matrix_spiral_order`,
`matrix_search_sorted`, plus `matrix_from_rows` / `matrix_to_rows`

## Concept
A matrix is a grid of numbers with m rows and n columns. R has a matrix type
with `+`, `%*%` and `t()` built in; this lesson writes the operations out with
explicit index loops, because the index arithmetic is the part that carries
over to every language (and to interview questions), and the unit tests
compare the results with R's built-ins.

**Inputs** are either a base R numeric matrix or a **list of rows** such as
`list(c(1, 2), c(3, 4))` (the JSON shape `[[1, 2], [3, 4]]`). A *valid*
matrix is 0 × 0 (`list()`), or has at least one row and one column with all
rows of equal length; `list(numeric(0))` (`[[]]`) and ragged rows are errors.
**Results** are base R matrices; `matrix_to_rows()` turns one back into a list
of rows. These are plain functions, not a class, because a matrix value has
no state to protect.

## How it works
* **add**: `out[i, j] = a[i, j] + b[i, j]`; the shapes must be equal.
* **multiply** (m × k) · (k × n) → m × n: `out[i, j] = sum over t of a[i, t] * b[t, j]`,
  the dot product of row i of `a` and column j of `b`. The *inner* dimensions
  must match: `ncol(a) == nrow(b)`.
* **transpose**: `out[j, i] = a[i, j]`, m × n → n × m.
* **rotate 90° clockwise** into a NEW n × m matrix: with 0-based positions
  `out[j][m - 1 - i] = a[i][j]`. The first row becomes the last column.
  (Same as transposing, then reversing each row.)
* **spiral order**: keep four boundaries; walk the top row left→right, the
  right column down, the bottom row right→left, the left column up, then
  shrink the boundaries and repeat. When a single row or column is left it
  is walked **once**: the bottom-row and left-column steps are skipped once
  the boundaries have met.
* **search in a row- and column-sorted matrix** (staircase walk): start at the
  top-right corner. Equal → found. Larger than the target → everything below
  in this column is larger too, step left. Smaller → everything to the left
  in this row is smaller too, step down. Each step discards a row or a
  column. With duplicates, the first position the walk meets is returned.

```
spiral of a 3 x 4 matrix        staircase search for 5
 1 → 2 → 3 → 4                   1  4  7 11   start at 11: > 5, go left
               ↓                 2  5  8 12   7 > 5, left; 4 < 5, down
 5 → 6 → 7   8                   3  6  9 16   5 == 5: found at (1, 1)
 ↑           ↓
 9 ← 10 ← 11 ← 12                order: 1 2 3 4 8 12 11 10 9 5 6 7
```

## Complexity
| Function | Time |
|---|---|
| `matrix_add`, `matrix_transpose`, `matrix_rotate_clockwise`, `matrix_spiral_order` | O(m·n) |
| `matrix_multiply` | O(m·k·n), O(n³) for square matrices |
| `matrix_search_sorted` | O(m + n) |

Strassen's sub-cubic multiplication is in
[algorithms/divideandconquer/strassen](../../algorithms/divideandconquer/README.md).

## When to use / when not
* Learn the index patterns here; in real R code use the built-ins (`a + b`,
  `a %*% b`, `t(a)`), which call optimised BLAS routines and are orders of
  magnitude faster than R loops.
* The staircase search needs rows AND columns sorted; for a matrix that is
  sorted as one long row-major list, binary search over `m·n` positions is O(log(mn)).

## API
| Function | Returns |
|---|---|
| `matrix_from_rows(a)` | numeric matrix; `tutorial_value_error` for an invalid matrix |
| `matrix_to_rows(m)` | list of numeric row vectors (`list()` for 0 rows) |
| `matrix_add(a, b)` | m × n matrix; `tutorial_value_error` if the shapes differ |
| `matrix_multiply(a, b)` | m × n matrix; `tutorial_value_error` if `ncol(a) != nrow(b)` |
| `matrix_transpose(a)`, `matrix_rotate_clockwise(a)` | n × m matrix |
| `matrix_spiral_order(a)` | numeric vector |
| `matrix_search_sorted(a, target)` | `c(row, col)` 0-based, or `c(-1, -1)` |

## Usage
```r
source("load_all.R")
a <- list(c(1, 2, 3), c(4, 5, 6))
matrix_to_rows(matrix_rotate_clockwise(a))           # list(c(4, 1), c(5, 2), c(6, 3))
matrix_multiply(a, matrix_transpose(a))              # 2 x 2: 14 32 / 32 77
matrix_spiral_order(list(1:4, 5:8, 9:12))            # 1 2 3 4 8 12 11 10 9 5 6 7
matrix_search_sorted(list(c(1, 4), c(2, 5)), 5)      # 1 1
```

## Common mistakes
* Spiral order on a single remaining row or column walking it twice
  (there and back), e.g. on 3 × 4 and 4 × 3 matrices.
* Rotating a rectangle into an m × n result instead of n × m.
* Checking `ncol(a) == ncol(b)` (or comparing outer dimensions) before multiplying.
* Starting the staircase search at the top-left corner, where both moves increase.
* Using `seq(lo, hi)` or `lo:hi` when `lo > hi`: in R it counts *down*
  (`3:1`), which is why the spiral guards every side with a boundary check.

## How to run
[`matrix.R`](matrix.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/matrix/matrix.R
```

## Related lessons
* [Dynamic array](../array/README.md) (row-major storage),
  [binary search](../../algorithms/searching/binarysearch/README.md).
