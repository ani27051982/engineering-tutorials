# Quick sort (Rust)

`quick_sort` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_quicksort`.

```bash
cd dsa/rust
cargo run --example sorting_quicksort    # or: make run EXAMPLE=sorting_quicksort
```

## What it is

Pick a **pivot**, rearrange the elements into "smaller than the pivot", "equal" and "greater",
then sort the two outer parts. Usually the fastest comparison sort in memory, but a careless
version degrades to O(n²) and overflows the stack on sorted input. This one has three defences.

## How it works

1. **Median-of-three pivot**: the median of the first, middle and last element. On sorted or
   reversed input that is the true median, so the split is even.
2. **Three-way partition** (Dutch national flag): one pass with three indexes keeps
   `[0, lt) < pivot`, `[lt, i) == pivot`, `[gt, len) > pivot`. All copies of the pivot are done
   after one pass, so many equal keys do not degrade it.
3. **Recurse on the smaller part, loop on the larger**: the recursive call gets at most half the
   elements, so the recursion depth is at most log₂ n.

## Complexity

| | |
|---|---|
| Time | O(n log n) expected; O(n) when all keys are equal; O(n²) only on contrived inputs |
| Extra space | O(log n) stack (plus the output copy) |
| Stable | no: partitioning swaps distant elements |

## When to use it

General-purpose in-memory sorting when stability is not required. `slice::sort_unstable` is a
pattern-defeating quicksort (quicksort + heapsort fallback + insertion sort for short runs).

## Usage

```rust
use dsa::algorithms::sorting::quicksort::quick_sort;

let sorted: Vec<i32> = (0..10_000).collect();
assert_eq!(quick_sort(&sorted), sorted);      // no stack overflow, no O(n²)
assert_eq!(quick_sort(&[3, 1, 3, 3, 2]), vec![1, 2, 3, 3, 3]);
```

## Common mistakes

* First- or last-element pivot plus recursing into both sides: depth n and O(n²) on sorted input
  (guarded by `quick_sort_on_10000_sorted_elements_does_not_overflow_the_stack`).
* Two-way partitioning with many equal keys (guarded by
  `quick_sort_on_10000_equal_elements_is_not_quadratic_or_deep`).
* Advancing `i` after swapping with `gt`: the element swapped in has not been examined yet.
* Expecting stability.
