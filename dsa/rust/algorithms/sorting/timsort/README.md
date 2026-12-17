# Timsort, simplified (Rust)

`tim_sort`, `tim_sort_by`, `tim_sort_by_key` and `MIN_RUN` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_timsort`.

```bash
cd dsa/rust
cargo run --example sorting_timsort    # or: make run EXAMPLE=sorting_timsort
```

## What it is

The hybrid sort behind Python's `sorted` and Java's `Arrays.sort` for objects (Rust's stable
`slice::sort` is a close relative). Real data often contains ordered stretches; Timsort detects
them ("natural runs"), makes short runs longer with binary insertion sort, and merges runs with a
stack whose size rules keep merges balanced. This version fixes `MIN_RUN = 32` and leaves out
galloping mode; the output is the same, only some constant factors differ.

## How it works

1. **Find a run** from the current position: non-descending (`a[i] <= a[i+1]`) or **strictly**
   descending (`a[i] > a[i+1]`). A strictly descending run is reversed in place; a non-strict one
   is never reversed, because reversing equal keys would break stability.
2. **Extend short runs**: if the run is shorter than `min(MIN_RUN, remaining)`, extend it to that
   length with binary insertion sort. The insertion point is the *upper* bound (after equal keys),
   again for stability.
3. **Push and collapse**: push `(start, length)` on the run stack. With lengths `…, W, Z, Y, X`
   (X on top), merge while `Z <= Y + X` or `W <= Z + Y` (merge Y with the smaller of Z and X), or
   `Y <= X` (merge Y and X). These invariants make run lengths grow at least like Fibonacci
   numbers, so the stack stays O(log n) deep. (The `W` condition is the 2015 correction found by
   formal verification of the original rule.)
4. At the end, merge everything left, always merging the middle run with its smaller neighbour.
5. **Merging** copies the left run aside and merges back into place; on ties the left run's
   element goes first (stability).

## Complexity

| | |
|---|---|
| Time | O(n log n) worst, O(n) on sorted or reverse-sorted input (one run, no merge) |
| Extra space | O(n) (a copy of the left run during a merge) |
| Stable | yes |

## When to use it

It *is* the default sort of several languages: a great general-purpose stable sort, especially on
partially ordered data (appending to a sorted list, concatenated sorted files). Implement it
yourself only to learn; in Rust call `slice::sort`.

## Usage

```rust
use dsa::algorithms::sorting::timsort::{tim_sort, tim_sort_by_key};

let input: Vec<i32> = (0..50).chain((0..50).rev()).collect(); // two natural runs
let mut expected = input.clone();
expected.sort();
assert_eq!(tim_sort(&input), expected);

let records = [(5, "a"), (5, "b"), (4, "c")];
assert_eq!(tim_sort_by_key(&records, |r| r.0), vec![(4, "c"), (5, "a"), (5, "b")]);
```

## Common mistakes

* Treating `a[i] >= a[i+1]` as descending and reversing it: equal keys swap
  (named bug `tim_sort_does_not_reverse_non_strict_descending_runs`).
* Binary insertion at the *lower* bound (before equal keys): unstable.
* Taking from the right run on ties during a merge.
* The original two-condition stack rule, which can let the invariants fail deep in the stack.

## Related lessons

[mergesort](../mergesort/README.md) (the merge step), [insertionsort](../insertionsort/README.md)
(short runs), [shellsort](../shellsort/README.md).
