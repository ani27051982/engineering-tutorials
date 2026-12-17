# Bubble sort (Rust)

`bubble_sort`, `bubble_sort_by` and `bubble_sort_by_key` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_bubblesort`.

```bash
cd dsa/rust
cargo run --example sorting_bubblesort    # or: make run EXAMPLE=sorting_bubblesort
```

## What it is

The simplest exchange sort: sweep the list, swapping every adjacent pair that is out of order.
After each pass the largest remaining element has "bubbled" to the end of the unsorted part. It
is mostly a teaching tool, but it shows two ideas worth knowing: the shrinking unsorted boundary
and the early exit.

## How it works

1. Copy the input (the original is never touched).
2. Sweep `items[0..end]`: whenever `items[i + 1] < items[i]` (strictly), swap them.
3. After the sweep, the largest element of that range sits at `end - 1`, so shrink `end` by one.
4. If a sweep made no swap, everything is in order: stop early.

```
[5, 1, 4, 2]  pass 1 → [1, 4, 2, 5]   (5 bubbled to the end)
              pass 2 → [1, 2, 4, 5]
              pass 3 → no swap, stop
```

## Complexity

| | |
|---|---|
| Time | O(n²) worst and average, O(n) best (sorted input: one pass, no swap) |
| Extra space | O(1) besides the output copy |
| Stable | yes: equal neighbours are never swapped |

## When to use it

Teaching, or tiny inputs that are almost sorted (one pass confirms it). For anything else
insertion sort does fewer moves with the same simplicity, and `slice::sort` is far faster.

## Usage

```rust
use dsa::algorithms::sorting::bubblesort::{bubble_sort, bubble_sort_by_key};

assert_eq!(bubble_sort(&[3, 1, 2]), vec![1, 2, 3]);
// Stable by key: records with equal keys keep their input order.
let records = [(2, "b"), (1, "z"), (2, "a")];
assert_eq!(bubble_sort_by_key(&records, |r| r.0), vec![(1, "z"), (2, "b"), (2, "a")]);
```

## Common mistakes

* No early exit: sorted input still costs n − 1 full passes (unit test
  `sorted_input_takes_exactly_one_pass`).
* Swapping on `<=` instead of `<`: equal keys trade places and the sort is no longer stable.
* Sweeping the whole slice every pass instead of the shrinking unsorted part.

## Related lessons

[insertionsort](../insertionsort/README.md) (same O(n²) family, fewer moves),
[selectionsort](../selectionsort/README.md) (fewest swaps), [timsort](../timsort/README.md)
(uses insertion on short runs).
