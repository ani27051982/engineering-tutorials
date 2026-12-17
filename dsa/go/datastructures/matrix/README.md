# Matrix operations (Go)

Package `tutorials/dsa/datastructures/matrix`, file `matrix.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/matrix/demo
```

## What it is

Free functions over integer matrices given as a slice of rows (`[][]int`):
`Add`, `Multiply`, `Transpose`, `RotateClockwise`, `SpiralOrder` and
`SearchSorted`. Every function validates its input first:

* a valid matrix is `[][]int{}` (0 x 0) or a non-empty list of non-empty
  rows of equal length;
* `[[]]` and ragged rows are `ErrNotRectangular`.

Results are always new matrices; inputs are never modified.

## How it works

* **Add**: element-wise sum; shapes must match (`ErrShapeMismatch`).
* **Multiply**: `(m x k)(k x n) = m x n`,
  `out[i][j] = sum over t of a[i][t] * b[t][j]`. The INNER dimensions must
  agree (`ErrInnerDimension`). The loop order i-t-j reads `b` and writes
  `out` row by row, which is cache-friendly.
* **Transpose**: `out[j][i] = a[i][j]`, m x n becomes n x m.
* **RotateClockwise**: `out[j][m-1-i] = a[i][j]`: the first row becomes the
  last column. m x n becomes n x m, so a rectangular matrix cannot be
  rotated in place.

```
1 2 3    rotate     4 1
4 5 6    ------>    5 2
                    6 3
```

* **SpiralOrder**: four boundaries `top, bottom, left, right`; walk the top
  row right, the right column down, the bottom row left, the left column up,
  then shrink all four. A single remaining row or column is walked once
  (the guards `top < bottom` and `left < right`).

```
 1  2  3  4
 5  6  7  8    ->  1 2 3 4 8 12 11 10 9 5 6 7
 9 10 11 12
```

* **SearchSorted** (rows and columns ascending): start at the top-right
  corner. Equal: found. Larger than the target: everything below is larger
  too, move left. Smaller: everything to the left is smaller too, move down.
  Each step discards a row or a column, so it is O(m + n); it returns the
  first position the walk meets, or `(-1, -1)`.

## Complexity

| Function | Time | Extra space |
|---|---|---|
| `Add`, `Transpose`, `RotateClockwise`, `SpiralOrder` | O(mn) | O(mn) result |
| `Multiply` | O(mnk) | O(mn) result |
| `SearchSorted` | O(m + n) | O(1) |
| `Shape` (validation) | O(m) | O(1) |

## When to use it

* Grids, images, game boards, adjacency matrices, linear algebra basics.
* `SearchSorted` whenever data is sorted in two directions (a Young
  tableau); for a fully sorted matrix (each row continues the previous one)
  a single binary search over m*n cells is O(log mn).
* For serious numeric work use a library (gonum) with float matrices,
  blocking and BLAS; Strassen's O(n^2.81) multiplication lives in
  `algorithms/divideandconquer/strassen`.

## API

```go
var ErrNotRectangular, ErrShapeMismatch, ErrInnerDimension

func Shape(a [][]int) (rows, cols int, err error)
func Add(a, b [][]int) ([][]int, error)
func Multiply(a, b [][]int) ([][]int, error)
func Transpose(a [][]int) ([][]int, error)
func RotateClockwise(a [][]int) ([][]int, error)
func SpiralOrder(a [][]int) ([]int, error)
func SearchSorted(a [][]int, target int) (row, col int, err error) // (-1, -1) if absent
```

## Usage

```go
a := [][]int{{1, 2, 3}, {4, 5, 6}}
r, _ := matrix.RotateClockwise(a)
s, _ := matrix.SpiralOrder(a)
fmt.Println(r, s) // [[4 1] [5 2] [6 3]] [1 2 3 6 5 4]
```

## Common mistakes

* **Checking the wrong dimensions in Multiply**: it is `cols(a) == rows(b)`,
  not equal shapes.
* **Rotating a rectangular matrix in place** (transpose + reverse rows only
  works for squares): the result has swapped dimensions.
* **Walking a single remaining row or column twice** in the spiral (the 3x4
  and 4x3 cases).
* **Starting the staircase search at the top-left** (or bottom-right): both
  neighbours are then larger (smaller), so neither move discards anything.
* **Accepting `[[]]` or ragged rows**: index errors later; validate first.

## Related lessons

* `algorithms/divideandconquer/strassen`: faster multiplication.
* `algorithms/searching/binarysearch`: one-dimensional sorted search.
* `datastructures/graph`: the adjacency matrix representation.
