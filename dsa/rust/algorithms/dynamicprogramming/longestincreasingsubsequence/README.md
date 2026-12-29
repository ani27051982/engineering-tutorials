# Longest increasing subsequence (Rust)

`lis_length` and `lis_sequence` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_longestincreasingsubsequence`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_longestincreasingsubsequence    # or: make run EXAMPLE=dynamicprogramming_longestincreasingsubsequence
```

## What it is

A subsequence keeps elements in their original order but may skip some. The longest increasing
subsequence (LIS) is the longest one whose values are **strictly** increasing: for
`[10, 9, 2, 5, 3, 7, 101, 18]` it has length 4, for example `2, 5, 7, 101`. Equal values do not
count as increasing, so `[7, 7, 7, 7]` has an LIS of length 1.

## How it works

**Length, O(n log n), patience sorting (`lis_length`).**

1. Keep `tails`: `tails[k]` is the smallest value that ends an increasing subsequence of length
   `k + 1` seen so far. It is always strictly increasing.
2. For each `x`, binary-search the first tail `>= x` (the *lower bound*). Replace it with `x`, or
   append `x` if every tail is smaller: `x` extends the longest subsequence.
3. The answer is `tails.len()`.

The lower bound is what makes it *strict*: a value equal to a tail replaces it instead of growing
the list.

**The sequence itself, O(n²) (`lis_sequence`).** Many subsequences can be longest; the contract
returns the one whose **indices** are lexicographically smallest:

1. Right to left, `best[i]` = length of the longest increasing subsequence that *starts* at `i`:
   `1 + max(best[j])` over `j > i` with `nums[j] > nums[i]`.
2. Left to right with `need = max(best)`: take `nums[i]` when `best[i] == need` and it is larger
   than the last value taken, then `need -= 1`.

## Complexity

| Function | Time | Extra space |
|---|---|---|
| `lis_length` | O(n log n) | O(n) |
| `lis_sequence` | O(n²) | O(n) |
| textbook DP (`len[i] = 1 + max len[j]`, j < i) | O(n²) | O(n) |

## When to use it

Longest chain of nested boxes or envelopes (after sorting one dimension), longest rising trend in a
series, the minimum number of deletions to make a sequence strictly increasing (`n − LIS`), and as
a building block for patience-diff style algorithms. Not for *contiguous* runs: that is a simple O(n) scan.

## Usage

```rust
use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::{lis_length, lis_sequence};

assert_eq!(lis_length(&[10, 9, 2, 5, 3, 7, 101, 18]), 4);
assert_eq!(lis_sequence(&[10, 9, 2, 5, 3, 7, 101, 18]), vec![2, 5, 7, 101]);
assert_eq!(lis_length(&[7, 7, 7, 7]), 1);
```

## Common mistakes

* Non-strict comparison (`<=`), or an *upper* bound in patience sorting: `[7, 7, 7, 7]` would give 4.
* Reading `tails` as an LIS: it has the right length but is usually not a subsequence at all.
* Reconstructing from patience piles and expecting the canonical answer: it gives
  `[2, 3, 7, 18]` here, also valid, but not the contract's `[2, 5, 7, 101]`.

## Related lessons

[longestcommonsubsequence](../longestcommonsubsequence/README.md) (LIS of `a` = LCS of `a` and its
sorted distinct values), [binarysearch](../../searching/binarysearch/README.md) (`lower_bound`),
[editdistance](../editdistance/README.md).
