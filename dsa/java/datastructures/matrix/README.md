# Matrix (`Matrix`)

An immutable integer matrix with the operations that come up again and again: add, multiply,
transpose, rotate 90° clockwise, spiral order, and searching a matrix whose rows and columns are
both sorted. A **valid** matrix is 0 × 0 (no rows) or a non-empty list of non-empty rows of
equal length; `[[]]` and ragged rows are rejected when the matrix is created, so every
operation can trust the shape. Results are new matrices.

## How it works
- **add**: element-wise; shapes must match.
- **multiply** (m×k)·(k×n) → m×n: `out[i][j] = Σ_t a[i][t]·b[t][j]`. The *inner* dimensions must
  agree (`cols(a) == rows(b)`). The loops run i, t, j so both inputs are read row by row
  (cache-friendly).
- **transpose**: `out[j][i] = a[i][j]`; m×n becomes n×m.
- **rotateClockwise**: `out[j][m−1−i] = a[i][j]`: the first row becomes the last column, and an
  m×n matrix becomes n×m. (Transpose-then-reverse-rows does the same in place, but only for
  squares.)
- **spiralOrder**: four bounds (top, bottom, left, right) shrink after each lap: top row →,
  right column ↓, bottom row ←, left column ↑. When one row or column remains it is walked once.
- **searchSorted**: the staircase walk from the top-right corner. Equal → found; larger →
  everything below in this column is larger too, move left; smaller → everything to the left in
  this row is smaller too, move down. Every step drops a row or a column.

```
spiral of 3×4                     staircase search for 6
 1 → 2 → 3 → 4                    1   4   7 ← 11  start
             ↓                    2   5 ← 8   12
 5 → 6 → 7   8                    3   6   9   16
 ↑           ↓                        ↑ found at [2, 1]
 9 ←10 ←11 ←12                    11>6 left, 7>6 left, 4<6 down, 5<6 down, 6 found
result: 1 2 3 4 8 12 11 10 9 5 6 7
```

## Complexity (m × n, inner dimension k)
| Operation | Time |
|---|---|
| `add`, `transpose`, `rotateClockwise`, `spiralOrder` | O(mn) |
| `multiply` | O(mnk) (Strassen's O(n^2.81) is in [divideandconquer](../../algorithms/divideandconquer/README.md)) |
| `searchSorted` | O(m + n) |
| Space | each result is a new O(mn) array |

## When to use it
- Grids, images, game boards, linear algebra exercises, dynamic-programming tables.
- For numerical work use a library (EJML, ND4J, Apache Commons Math): they handle doubles,
  sparsity and fast kernels.

## API
| Method | Behaviour |
|---|---|
| `Matrix.of(int[][] rows)` | copies; `IllegalArgumentException` for `[[]]` or ragged rows |
| `rows()`, `cols()`, `get(i, j)`, `toArray()` | `toArray` returns a copy |
| `add(b)`, `multiply(b)` | `IllegalArgumentException` on a shape mismatch, `ArithmeticException` on int overflow |
| `transpose()`, `rotateClockwise()` | new matrices |
| `spiralOrder()` | `List<Integer>` |
| `searchSorted(target)` | `{row, col}` or `{-1, -1}` |
| `equals`, `hashCode`, `toString` | by shape and entries |

## Usage
```java
Matrix a = Matrix.of(new int[][] {{1, 2, 3}, {4, 5, 6}});
a.transpose();                     // [[1, 4], [2, 5], [3, 6]]
a.multiply(a.transpose());         // [[14, 32], [32, 77]]
a.rotateClockwise();               // [[4, 1], [5, 2], [6, 3]]
a.spiralOrder();                   // [1, 2, 3, 6, 5, 4]
```

## Common mistakes
- Checking `rows(a) == rows(b)` (or square shapes) instead of `cols(a) == rows(b)` before
  multiplying.
- Rotating a rectangle into an array of the original shape.
- Spiral order that walks the last single row or column twice.
- Staircase search starting at the top-left (both moves increase, so there is no decision).
- Silent `int` overflow in sums of products.

## How to run
`Matrix` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=datastructures.matrix.Matrix
# or, without make:
mvn -q compile && java -cp target/classes datastructures.matrix.Matrix
```

## Related lessons
[array](../array/README.md), [strassen and divide and conquer](../../algorithms/divideandconquer/README.md),
[binarysearch](../../algorithms/searching/binarysearch/README.md),
[dynamicprogramming](../../algorithms/dynamicprogramming/README.md) (2-D tables).
