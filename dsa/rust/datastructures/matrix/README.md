# Matrix (Rust)

`Matrix` in [`mod.rs`](mod.rs): a rectangular grid of `i64` values with the classic operations and
grid puzzles (rotation, spiral order, staircase search).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `matrix`.

```bash
cd dsa/rust
cargo run --example matrix    # or: make run EXAMPLE=matrix
```

## What it is

`rows × cols` numbers stored **row-major** in one flat `Vec`: entry `(i, j)` is `data[i * cols + j]`.
One allocation with rows next to each other in memory, which is how C, NumPy and graphics code lay
matrices out (and why walking row by row is faster than column by column).

A valid matrix is either empty (0 × 0, written `[]`) or a non-empty list of non-empty rows of equal
length. `[[]]` (`MatrixError::EmptyRow`) and ragged rows (`MatrixError::Ragged`) are rejected when
the matrix is built, so every operation can trust the shape.

## How it works

1. **add**: same shape required (`ShapeMismatch` otherwise); add entry by entry.
2. **multiply** `(m × k)·(k × n) → m × n`: entry `(i, j)` is the dot product of row `i` and column
   `j`. The left's column count must equal the right's row count (`InnerDimensionMismatch`), which
   is a different check from "same shape".
3. **transpose**: `out[j][i] = a[i][j]`, m × n → n × m.
4. **rotate_clockwise**: `out[j][m − 1 − i] = a[i][j]`, m × n → n × m; equivalently transpose, then
   reverse each row. A new matrix, so rectangular inputs work.
5. **spiral_order**: keep four bounds (top, bottom, left, right). Read the top row left to right,
   the right column down, then the bottom row right to left **only if** the ring has two rows, and
   the left column up **only if** it has two columns; shrink the bounds and repeat.
6. **search_sorted(target)** for a matrix whose rows and columns both ascend: start at the top-right
   corner. Equal: found. Larger than the target: move left (the whole column below is larger too).
   Smaller: move down (the whole row to the left is smaller too). Each step discards a row or a
   column.

## Complexity

| Operation | Result shape | Time |
|---|---|---|
| `from_rows`, `to_rows` | | O(mn) |
| `add` | m × n | O(mn) |
| `multiply` | (m × k)(k × n) → m × n | O(mnk) |
| `transpose`, `rotate_clockwise` | n × m | O(mn) |
| `spiral_order` | m·n values | O(mn) |
| `search_sorted` | position | O(m + n) |
| `get`, `shape` | | O(1) |

## When to use it

Grids (images, game boards, dynamic-programming tables), graph adjacency matrices, linear
transformations. For numerical work use a library (`ndarray`, `nalgebra`) with optimised, cache-aware
multiplication; for big square products see [Strassen](../../algorithms/divideandconquer/strassen/README.md).

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `new(rows)` | `Matrix::from_rows(&[Vec<i64>])` | `Result<Matrix, MatrixError>` |
| `add(other)` / `multiply(other)` | same, `&Matrix` | `Result<Matrix, MatrixError>` |
| `transpose()`, `rotate_clockwise()` | same | `Matrix` |
| `spiral_order()` | same | `Vec<i64>` |
| `search_sorted(target)` | same | `Option<(usize, usize)>` (fixtures: missing is `[-1, -1]`) |
| `shape()`, `get(i, j)`, `to_rows()` | same | `(usize, usize)`, `Option<i64>`, `Vec<Vec<i64>>` |

## Usage

```rust
use dsa::datastructures::matrix::Matrix;

let a = Matrix::from_rows(&[vec![1, 2, 3], vec![4, 5, 6]])?;
assert_eq!(a.rotate_clockwise().to_rows(), vec![vec![4, 1], vec![5, 2], vec![6, 3]]);
assert_eq!(a.spiral_order(), vec![1, 2, 3, 6, 5, 4]);
let product = a.multiply(&a.transpose())?; // 2 × 3 times 3 × 2
assert_eq!(product.to_rows(), vec![vec![14, 32], vec![32, 77]]);
assert!(a.multiply(&a).is_err()); // 2 × 3 times 2 × 3 is undefined
assert_eq!(a.search_sorted(5), Some((1, 1)));
```

## Common mistakes

* Walking a single remaining row or column twice in the spiral (`spiral_single_row_or_column_not_repeated`).
* Rotating in place as if the matrix were square, keeping the old dimensions
  (`rotate_clockwise_rectangular_swaps_dimensions`).
* Checking "same shape" instead of inner dimensions before multiplying (`multiply_checks_inner_dimensions`).
* Swapping `i * cols + j` for `i * rows + j` in a flat layout; it only works for square matrices.
* Starting the staircase search at the top-left, where both directions increase.

## Related lessons

[Array](../array/README.md), [graph](../graph/README.md) (adjacency matrix),
[Strassen](../../algorithms/divideandconquer/strassen/README.md),
[matrix chain multiplication](../../algorithms/dynamicprogramming/matrixchainmultiplication/README.md),
[binary search](../../algorithms/searching/binarysearch/README.md).
