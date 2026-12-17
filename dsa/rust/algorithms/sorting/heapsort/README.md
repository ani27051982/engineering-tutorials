# Heap sort (Rust)

`heap_sort` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_heapsort`.

```bash
cd dsa/rust
cargo run --example sorting_heapsort    # or: make run EXAMPLE=sorting_heapsort
```

## What it is

Uses a binary **max-heap** stored inside the array itself (children of index `i` are `2i + 1`
and `2i + 2`): the largest element is always at index 0. Repeatedly moving it to the end sorts
the array with no extra memory and no bad cases.

## How it works

1. **Heapify** bottom-up: for every parent from the last one (`n/2 − 1`) down to 0, *sift down*:
   swap it with its larger child until it is at least as large as both children. Leaves are
   already heaps, which is why the loop starts at the last parent. This phase is O(n).
2. For `end = n − 1` down to 1: swap `items[0]` (the max of `items[..=end]`) into `items[end]`,
   its final place, then sift the new root down within `items[..end]`.

## Complexity

| | |
|---|---|
| Time | O(n log n) best, average and worst |
| Extra space | O(1) (plus the output copy) |
| Stable | no |

## When to use it

When you need a guaranteed O(n log n) bound with O(1) extra memory (embedded systems; the
fallback inside introsort). In practice it is slower than quicksort because it jumps around the
array (poor cache locality).

## Usage

```rust
use dsa::algorithms::sorting::heapsort::heap_sort;

assert_eq!(heap_sort(&[12, 11, 13, 5, 6, 7]), vec![5, 6, 7, 11, 12, 13]);
```

## Common mistakes

* Building the heap top-down with repeated inserts: O(n log n) instead of O(n) (still correct).
* Sifting down within the whole array instead of the shrinking prefix `items[..end]`, which drags
  already-placed maxima back into the heap.
* Comparing only with the left child, or picking the smaller child: the heap property breaks.
