# Matrix (`Matrix`)

A 2-D grid of integers with the operations every programmer meets: addition,
multiplication, transpose, rotation, spiral traversal and search in a sorted
matrix. The class is **immutable**: each operation returns a new `Matrix`.

File: [`matrix.js`](matrix.js)

A **valid** matrix is `[]` (0 x 0) or a non-empty list of non-empty rows of equal
length. `[[]]` and ragged rows are rejected when the matrix is built, so every
operation can trust the shape. Below, the matrix is m x n (m rows, n columns).

## How each operation works
- **add**: same shape required; `out[i][j] = a[i][j] + b[i][j]`.
- **multiply**: (m x k) · (k x n) → m x n with `out[i][j] = Σ_t a[i][t] · b[t][j]`. The
  INNER dimensions must match. The loops run in i, t, j order so both matrices are read
  row by row (cache friendly).
- **transpose**: n x m, `out[j][i] = a[i][j]`.
- **rotateClockwise**: n x m, `out[j][m-1-i] = a[i][j]` (= transpose, then reverse each row).
  A rectangular matrix swaps its dimensions; the in-place layer trick works only for squares.
- **spiralOrder**: keep four bounds `top, bottom, left, right`; walk the top row →, the right
  column ↓, the bottom row ←, the left column ↑, then shrink the bounds. When one row or one
  column is left, walk it once (skip the return legs).
- **searchSorted** (rows AND columns ascending): start top-right; equal → found; larger →
  move left (the whole column below is larger); smaller → move down (the whole row to the
  left is smaller). Each step drops a row or a column: O(m + n).

```
spiral of 3 x 4:          staircase search for 5:
 1 → 2 → 3 → 4             1  4  7  11  ← start (11 > 5: left)
             ↓             2  5  8  12      7 > 5: left; 4 < 5: down
 5 → 6 → 7   8             3  6  9  16      5 == 5: found at [1, 1]
 ↑           ↓
 9 ←10 ←11 ←12            → 1 2 3 4 8 12 11 10 9 5 6 7
```

## Complexity

| Operation | Time | Space |
|---|---|---|
| construction, `toRows` | O(mn) | O(mn) |
| `add`, `transpose`, `rotateClockwise` | O(mn) | O(mn) |
| `multiply` (m x k by k x n) | O(mnk) | O(mn) |
| `spiralOrder` | O(mn) | O(mn) output |
| `searchSorted` | O(m + n) | O(1) |

## When to use it
- Grids, images, game boards, linear algebra basics, graph adjacency matrices.
- For large numeric work use typed arrays (`Float64Array`) in one flat buffer, or a
  library; for faster multiplication of big matrices see Strassen in
  `algorithms/divideandconquer`.

## API

| Method | Returns | Errors |
|---|---|---|
| `new Matrix(rows)`, `Matrix.fromRows(rows)` | matrix (rows copied) | `RangeError` for `[[]]` or ragged rows |
| `Matrix.zeros(m, n)` | m x n zeros | |
| `rowCount()`, `columnCount()`, `get(i, j)` | numbers | `get`: `RangeError` out of range |
| `toRows()` | copy of the rows (`[]` for 0 x 0) | |
| `add(other)` | matrix | `RangeError` if shapes differ |
| `multiply(other)` | matrix | `RangeError` if `columnCount() !== other.rowCount()` |
| `transpose()`, `rotateClockwise()` | matrix | |
| `spiralOrder()` | list of entries | |
| `searchSorted(target)` | `[row, col]` or `[-1, -1]` | |

## Usage

```js
import { Matrix } from './index.js';

const a = Matrix.fromRows([[1, 2, 3], [4, 5, 6]]);
a.transpose().toRows();                  // [[1, 4], [2, 5], [3, 6]]
a.multiply(a.transpose()).toRows();      // [[14, 32], [32, 77]]
a.rotateClockwise().toRows();            // [[4, 1], [5, 2], [6, 3]]
a.spiralOrder();                         // [1, 2, 3, 6, 5, 4]
Matrix.fromRows([[1, 3], [2, 4]]).searchSorted(4); // [1, 1]
```

## Common mistakes
- Spiral on a single remaining row/column walks it twice (forward and back).
- Rotating a rectangular matrix in place / keeping m x n instead of n x m.
- Multiplying when rows(a) == rows(b) instead of cols(a) == rows(b).
- Treating `[[]]` as an empty matrix: it is one row with zero columns, rejected here.
- Staircase search from the top-LEFT corner: both moves increase the value, so it cannot decide.

## How to run
`matrix.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node datastructures/matrix/matrix.js
```

## Related lessons
- [`../graph`](../graph/README.md): the adjacency matrix representation.
- [`../../algorithms/divideandconquer`](../../algorithms/divideandconquer/README.md): Strassen multiplication.
- [`../../algorithms/searching`](../../algorithms/searching/README.md): binary search, the 1-D cousin of the staircase.
- Regression bugs: `tests/regression/datastructures-matrix-bugs.test.js`.
