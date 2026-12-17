# Matrix (`Matrix`)

## What it is
A rectangular grid of integers with `m` rows and `n` columns, stored as a list of
rows, plus the classic whole-matrix operations: add, multiply, transpose, rotate,
spiral walk and search in a sorted matrix. A **valid** matrix is `[]` (0 x 0) or a
non-empty list of non-empty rows of equal length; `[[]]` and ragged rows raise
`ValueError` when the `Matrix` is built. `Matrix` is immutable: every operation
returns a new matrix (or a list).

## How it works
* **add**: element-wise, shapes must match.
* **multiply**: (m x k) . (k x n) -> m x n with `out[i][j] = sum(a[i][t] * b[t][j])`;
  the inner dimensions must agree. Loop order i, t, j reads both inputs row by row.
* **transpose**: m x n -> n x m, `out[j][i] = a[i][j]`.
* **rotate_clockwise**: m x n -> n x m, `out[j][m-1-i] = a[i][j]`: the first column read
  bottom-up becomes the first row. (The in-place "transpose, then reverse each row"
  trick only works for squares.)
* **spiral_order**: keep four bounds `top, bottom, left, right`; walk the top row, the
  right column, the bottom row backwards and the left column upwards, then shrink all
  four. When a single row or column remains, it is walked once (the bottom-row and
  left-column legs are skipped).
* **search_sorted(target)**: rows and columns ascend. Start at the **top-right**:
  equal: found; larger: everything below is larger, move left; smaller: everything to
  the left is smaller, move down. Each step drops a row or a column: O(m + n).

```
spiral of a 3 x 4 matrix              staircase search for 9
 1  2  3  4                            1  4  7 [11]  start: 11 > 9, go left
 5  6  7  8    -> 1 2 3 4 8 12         2  5 [8] 12   7 < 9 down, 8 < 9 down
 9 10 11 12       11 10 9 5 6 7        3  6 [9] 16   found at [2, 2]
```

## Complexity
| Operation | Time | Space of the result |
|---|---|---|
| construction, `add`, `transpose`, `rotate_clockwise`, `spiral_order` | O(mn) | O(mn) |
| `multiply` | O(mkn) | O(mn) |
| `search_sorted` | O(m + n) | O(1) |

## API
| Method | Returns | Errors |
|---|---|---|
| `Matrix(rows)` | matrix (copy of `rows`) | `ValueError` for `[[]]` or ragged rows |
| `shape` | `(rows, columns)` | |
| `to_rows()` | list of rows (`[]` for 0 x 0) | |
| `add(other)` | `Matrix` | `ValueError` if shapes differ |
| `multiply(other)` | `Matrix` | `ValueError` if `columns(self) != rows(other)` |
| `transpose()`, `rotate_clockwise()` | `Matrix` | |
| `spiral_order()` | `list[int]` | |
| `search_sorted(target)` | `[row, col]` of the first hit of the walk, or `[-1, -1]` | |

## When to use it
* Grids, images, game boards, adjacency matrices, linear transforms, dynamic
  programming tables.
* For numeric work at scale use NumPy; for very large multiplications see Strassen
  in [divideandconquer](../../algorithms/divideandconquer/README.md).

## Usage
```python
from datastructures.matrix import Matrix

a = Matrix([[1, 2, 3], [4, 5, 6]])
assert a.transpose().to_rows() == [[1, 4], [2, 5], [3, 6]]
assert a.rotate_clockwise().to_rows() == [[4, 1], [5, 2], [6, 3]]
assert a.multiply(a.transpose()).to_rows() == [[14, 32], [32, 77]]
assert a.spiral_order() == [1, 2, 3, 6, 5, 4]
assert Matrix([[1, 4], [2, 5]]).search_sorted(5) == [1, 1]
```

## Common mistakes
* Multiplying without checking the inner dimensions.
* Rotating a rectangle in place, or forgetting that its dimensions swap.
* Spiral walks that repeat the middle row or column of a 3 x 4 or 4 x 3 matrix.
* Starting the staircase search in the top-left corner (both moves increase the value).
* Accepting `[[]]` or ragged rows.

## How to run
Run the demo in `main()` at the end of `matrix.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.matrix.matrix
```

## Related lessons
[graph](../graph/README.md) (adjacency matrix), [array](../array/README.md),
[dynamic programming](../../algorithms/dynamicprogramming/README.md) (2-D tables).
