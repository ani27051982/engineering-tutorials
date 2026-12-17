# Quickselect (Rust)

`quickselect` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `divideandconquer_quickselect`.

```bash
cd dsa/rust
cargo run --example divideandconquer_quickselect    # or: make run EXAMPLE=divideandconquer_quickselect
```

## What it is

The k-th smallest value of a list **without sorting all of it**. `k` is 1-based (`k = 1` is the
minimum, `k = n` the maximum) and duplicates count separately, so the answer always equals
`sorted(items)[k − 1]`. Hoare's selection algorithm, the sibling of quicksort.

## How it works

1. Copy the input. Keep a range `lo..=hi` that must contain position `k − 1`.
2. **Lomuto partition** the range around its last element: move every value `< pivot` to the
   front, then swap the pivot right after them, at `store`. The pivot is now in its final sorted
   position.
3. If `store == k − 1`, return it. Otherwise continue in the **one** side that contains `k − 1`:
   `lo = store + 1` or `hi = store − 1`. (Quicksort would recurse into both.)

Lomuto always places the pivot, so the range shrinks every round, even when all values are equal.

## Complexity

| | |
|---|---|
| Time | O(n) average (n + n/2 + n/4 + … ≈ 2n); O(n²) worst case (sorted input with a last-element pivot) |
| Extra space | O(n) for the copy; O(1) more (a loop, no recursion) |

A random pivot makes the worst case very unlikely; the median-of-medians pivot guarantees O(n).

## When to use it

Medians and percentiles, "top k" items (everything left of position k after selection), and
outlier trimming. If you need many order statistics of the same data, sort once (O(n log n)); for a
stream, use a heap.

## Usage

```rust
use dsa::algorithms::divideandconquer::quickselect::quickselect;

assert_eq!(quickselect(&[3, 2, 1, 5, 6, 4], 2)?, 2);
assert_eq!(quickselect(&[7, 7, 7], 3)?, 7);
assert!(quickselect(&[1, 2, 3], 0).is_err()); // k is 1-based
```

## Common mistakes

* Treating k as 0-based.
* A Hoare-style partition that never moves on equal values, looping forever on `[4, 4, 4]`.
* Partitioning the caller's slice in place (this works on a copy).
* Recursing into both sides, which is quicksort: O(n log n) instead of O(n).

## Related lessons

[quicksort](../../sorting/quicksort/README.md), [heap](../../../datastructures/heap/README.md),
[mergesort (inversions)](../mergesort/README.md).
