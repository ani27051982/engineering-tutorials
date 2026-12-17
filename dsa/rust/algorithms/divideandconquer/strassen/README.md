# Strassen matrix multiplication (Rust)

`strassen` (and the schoolbook `naive_multiply`) in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `divideandconquer_strassen`.

```bash
cd dsa/rust
cargo run --example divideandconquer_strassen    # or: make run EXAMPLE=divideandconquer_strassen
```

## What it is

The schoolbook product of two n×n matrices needs n³ scalar multiplications. Splitting each matrix
into four quadrants gives eight quadrant products, still n³. Volker Strassen (1969) combined the
quadrants so that **seven** products suffice, which gives O(n^log₂7) ≈ O(n^2.81): the first proof
that matrix multiplication can beat n³.

## How it works

1. Check shapes; pad both operands with zeros to `s × s`, `s` the smallest power of two that is at
   least every dimension, so every split is even.
2. Split into quadrants `A11, A12, A21, A22` and `B11, …` and compute, recursively,
   * `M1 = (A11 + A22)(B11 + B22)`, `M2 = (A21 + A22)B11`, `M3 = A11(B12 − B22)`,
   * `M4 = A22(B21 − B11)`, `M5 = (A11 + A12)B22`, `M6 = (A21 − A11)(B11 + B12)`,
   * `M7 = (A12 − A22)(B21 + B22)`.
3. Combine: `C11 = M1 + M4 − M5 + M7`, `C12 = M3 + M5`, `C21 = M2 + M4`,
   `C22 = M1 − M2 + M3 + M6`.
4. Recurse down to 1×1 (this lesson does not cut over to the naive product, to keep it pure; real
   implementations switch below roughly 64×64), then cut the result back to rows(a) × cols(b).

Arithmetic is wrapping `i64`: sums like `A11 + A22` may overflow, but wrapping arithmetic is exact
modulo 2⁶⁴, so every entry whose true value fits in `i64` comes out exact.

## Complexity

| | |
|---|---|
| Time | O(s^2.81) with `s` the padded size (`T(n) = 7T(n/2) + O(n²)`); naive O(rows·inner·cols) |
| Extra space | O(s²) (quadrant copies), recursion depth log₂ s |

## When to use it

Large dense matrices where the constant factor pays off (hundreds of rows and up, usually as the
top levels of a hybrid with a tuned naive kernel). Not for small or sparse matrices, and use with
care for floating point: it is less numerically stable than the schoolbook product.

## Usage

```rust
use dsa::algorithms::divideandconquer::strassen::{naive_multiply, strassen};

let a = vec![vec![1, 2], vec![3, 4]];
let b = vec![vec![5, 6], vec![7, 8]];
assert_eq!(strassen(&a, &b)?, vec![vec![19, 22], vec![43, 50]]);
assert_eq!(strassen(&a, &b), naive_multiply(&a, &b));
assert!(strassen(&[vec![1, 2]], &[vec![1, 2]]).is_err()); // 1x2 times 1x2
```

## Common mistakes

* Not stripping the padding (`3x3 padded to 4` and the rectangular cases).
* A sign error in `C22 = M1 − M2 + M3 + M6`.
* Padding each operand to its own size instead of one common power of two.
* Accepting empty or ragged matrices; they are errors (`StrassenError`).

## Related lessons

[matrixchainmultiplication](../../dynamicprogramming/matrixchainmultiplication/README.md),
[matrix](../../../datastructures/matrix/README.md).
