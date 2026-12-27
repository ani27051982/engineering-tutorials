# Matrix chain multiplication (Rust)

`matrix_chain` in [`mod.rs`](mod.rs), returning a `MatrixChain { cost, parenthesization }`.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_matrixchainmultiplication`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_matrixchainmultiplication    # or: make run EXAMPLE=dynamicprogramming_matrixchainmultiplication
```

## What it is

Matrix products are associative, so `A1·A2·A3` can be computed as `(A1A2)A3` or `A1(A2A3)`, but the
work differs: with shapes 10×30, 30×5 and 5×60 the first order costs 4,500 scalar
multiplications and the second 27,000. Given the dimensions `dims` (matrix `Ai`, 1-based, is
`dims[i−1] × dims[i]`), find the cheapest order and write it down, for example `"((A1A2)A3)"`.

## How it works

1. `cost[i][j]` = cheapest way to multiply `Ai..Aj`; `cost[i][i] = 0`.
2. Splitting after `Ak` costs `cost[i][k] + cost[k+1][j] + dims[i−1]·dims[k]·dims[j]`: the two
   halves, then one final product of a `dims[i−1] × dims[k]` matrix with a `dims[k] × dims[j]` one.
3. Fill the table by chain length 2, 3, …, n, so both halves are always ready; remember the best
   `k` in `split[i][j]`.
4. **Tie-break:** scan `k` upwards and replace only on a strictly smaller cost, so the *first*
   minimising split wins. That makes the answer unique: `[10, 10, 10, 10]` gives `"(A1(A2A3))"`.
5. Rebuild the string from `split`: `"Ai"` for one matrix, `"(" + left + right + ")"` otherwise.

## Complexity

| | |
|---|---|
| Time | O(n³) (n² sub-chains × up to n splits) |
| Space | O(n²) for `cost` and `split` |

## When to use it

Ordering chains of matrix products (graphics transforms, tensor contractions, query plans), and as
the textbook example of **interval DP**, the same shape as optimal BST construction, polygon
triangulation and burst-balloons problems. For very long chains Hu-Shing is O(n log n).

## Usage

```rust
use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;

let best = matrix_chain(&[10, 30, 5, 60])?;
assert_eq!(best.cost, 4500);
assert_eq!(best.parenthesization, "((A1A2)A3)");
assert!(matrix_chain(&[5]).is_err());        // no matrix
assert!(matrix_chain(&[10, 0, 5]).is_err()); // dimension 0
```

## Common mistakes

* Off-by-one between matrix numbers and `dims` indexes: the shared dimension of split `k` is
  `dims[k]`.
* Taking the last minimising split (`<=`) instead of the first: different string on ties.
* Filling the table row by row instead of by chain length, reading halves not computed yet.
* Overflow in a split you do *not* want. For `[1, 2²², 2²², 2²²]` the best order costs 2⁴⁵, but the
  other split needs 2⁶⁶ multiplications for `A2A3` alone. Wrapped to 64 bits that is 0, so the worst
  order looks like the best. The code uses `saturating_mul` and `saturating_add`: a cost too large
  to count becomes `u64::MAX` and loses to any that fits (if every order is that expensive, the
  reported cost is `u64::MAX`).
* Accepting zero or negative dimensions; they are errors (`MatrixChainError`).

## Related lessons

[strassen](../../divideandconquer/strassen/README.md) (multiplying the matrices themselves),
[knapsack](../knapsack/README.md) and [longestcommonsubsequence](../longestcommonsubsequence/README.md)
(other table DPs).
