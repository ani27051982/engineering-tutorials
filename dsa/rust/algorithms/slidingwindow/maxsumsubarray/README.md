# Maximum sum subarray of size k (Rust)

`max_sum_subarray` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `slidingwindow_maxsumsubarray`.

```bash
cd dsa/rust
cargo run --example slidingwindow_maxsumsubarray    # or: make run EXAMPLE=slidingwindow_maxsumsubarray
```

## What it is

The largest sum of exactly `k` consecutive elements. Negative numbers are allowed. Summing every
window from scratch is O(n·k); a **fixed-size sliding window** is O(n).

## How it works

1. Sum the first window `nums[0..k]`; that is also the best so far.
2. Slide right one step at a time: add the element that enters (`nums[right]`) and subtract the one
   that leaves (`nums[right − k]`), and keep the maximum.
3. The loop runs up to and including the last window `nums[n−k..n]`.

The running sum is an `i128`, so no `i64` input overflows.

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(1) |

## When to use it

Moving sums and averages (sensor data, stock prices over k days, network throughput), "best k
consecutive" questions. For the best window of *any* length use Kadane's algorithm; for range sums
with updates use a [Fenwick or segment tree](../../../datastructures/rangequery/README.md).

## Usage

```rust
use dsa::algorithms::slidingwindow::maxsumsubarray::max_sum_subarray;

assert_eq!(max_sum_subarray(&[2, 1, 5, 1, 3, 2], 3)?, 9);
assert_eq!(max_sum_subarray(&[-8, -7, -9], 1)?, -7);
assert!(max_sum_subarray(&[1, 2], 3).is_err()); // k > len
```

## Common mistakes

* Starting `best` at 0: wrong when every window is negative (the all-negative case expects −7).
* An off-by-one that never considers the last window.
* Recomputing each window's sum (O(n·k)).
* Accepting `k = 0` or `k > len`; both are errors (`InvalidWindow`).

## Related lessons

[longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md),
[minimumwindowsubstring](../minimumwindowsubstring/README.md), [twopointers](../../twopointers/README.md).
