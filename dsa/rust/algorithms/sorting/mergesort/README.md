# Merge sort (Rust)

`merge_sort`, `merge_sort_by` (custom comparison) and `merge_sort_by_key` (order records by one
key, stable) in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_mergesort`.

```bash
cd dsa/rust
cargo run --example sorting_mergesort    # or: make run EXAMPLE=sorting_mergesort
```

## What it is

A divide-and-conquer sort: a list of one element is sorted, and two sorted lists can be merged
into one sorted list in linear time. Splitting in half until the pieces are trivial and merging
back up gives O(n log n) on every input.

## How it works

1. If the slice has 0 or 1 elements, return a copy: it is sorted.
2. Split it at the middle into `left` and `right`.
3. Sort both halves recursively.
4. Merge: keep one index into each sorted half, repeatedly copy the smaller front element to the
   output (the **left** one on a tie), then append whatever remains of either half.

## Complexity

| | |
|---|---|
| Time | O(n log n) best, average and worst: log₂ n levels, each merging n elements |
| Extra space | O(n) for the merge buffers, O(log n) recursion depth |
| Stable | yes, because ties take from the left half |

## When to use it

When you need a guaranteed O(n log n) or a stable sort (sorting records by one key while keeping
an earlier order), and for linked lists or external sorting (data on disk) where sequential access
is cheap. Rust's `slice::sort` is a merge-based stable sort.

## Usage

```rust
use dsa::algorithms::sorting::mergesort::merge_sort;

assert_eq!(merge_sort(&[38, 27, 43, 3, 9, 82, 10]), vec![3, 9, 10, 27, 38, 43, 82]);
assert_eq!(merge_sort::<i32>(&[]), vec![]);

// Stable by key: records with equal keys keep their input order.
use dsa::algorithms::sorting::mergesort::merge_sort_by_key;
let records = [(2, "b"), (1, "z"), (2, "a")];
assert_eq!(merge_sort_by_key(&records, |r| r.0), vec![(1, "z"), (2, "b"), (2, "a")]);
```

## Common mistakes

* `<` instead of `<=` in the merge comparison: still sorted, but no longer stable.
* Forgetting to append the leftover tail of one half after the loop.
* Splitting with `(lo + hi) / 2` on indexes that can overflow (here `split_at(len / 2)` cannot).
* Allocating a new buffer at every level when sorting huge inputs; production versions reuse one.

## Related lessons

[timsort](../timsort/README.md) (merges natural runs), [quicksort](../quicksort/README.md),
[kruskal](../../minimumspanningtree/kruskal/README.md) (uses `merge_sort_by_key` as its stable
sort).
