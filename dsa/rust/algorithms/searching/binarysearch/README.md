# Binary search (Rust)

`lower_bound`, `binary_search` and `search_rotated` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `searching_binarysearch`.

```bash
cd dsa/rust
cargo run --example searching_binarysearch    # or: make run EXAMPLE=searching_binarysearch
```

## What it is

On a sorted slice, compare the target with the middle element: that tells you which half cannot
contain it, so you discard that half. Each step halves the candidates, so 1,000,000 elements need
about 20 comparisons.

## How it works

`lower_bound(items, target)`, the building block:

1. Start with the half-open interval `[lo, hi) = [0, len)`.
2. While `lo < hi`: `mid = lo + (hi − lo) / 2`.
3. If `items[mid] < target`, the answer is right of `mid`: `lo = mid + 1`. Otherwise `mid` might
   be the answer: `hi = mid`.
4. When the interval is empty, `lo` is the first index with `items[lo] >= target` (or `len`).
   Invariant: everything before `lo` is `< target`, everything from `hi` on is `>= target`.

`binary_search` = `lower_bound`, then check `items[i] == target`. Because `lower_bound` finds the
**first** position, duplicates return their leftmost index (`slice::binary_search` in std may
return any of them).

`search_rotated` works on a sorted array of distinct values rotated at an unknown point
(`[4, 5, 6, 7, 0, 1, 2]`): at every step one of the two halves is in order; if the target lies in
that ordered half's range, keep it, otherwise keep the other half.

## Complexity

| Function | Precondition | Time | Extra space |
|---|---|---|---|
| `lower_bound` | sorted ascending | O(log n) | O(1) |
| `binary_search` | sorted ascending | O(log n) | O(1) |
| `search_rotated` | rotated sorted, distinct values | O(log n) | O(1) |

## When to use it

Any repeated lookup in sorted data; finding insertion points (`lower_bound`) to keep a `Vec`
sorted; counting occurrences (`lower_bound(x + 1) − lower_bound(x)`); range queries.

## Usage

```rust
use dsa::algorithms::searching::binarysearch::{binary_search, lower_bound, search_rotated};

let a = [1, 2, 2, 2, 3];
assert_eq!(binary_search(&a, &2), Some(1)); // leftmost
assert_eq!(lower_bound(&a, &4), 5);          // insertion point
assert_eq!(search_rotated(&[4, 5, 6, 7, 0, 1, 2], &0), Some(4));
```

## Common mistakes

* Returning as soon as `items[mid] == target`: that finds *a* match, not the leftmost one
  (guarded by `binary_search_returns_leftmost_duplicate_not_any_match`).
* Mixing `[lo, hi]` and `[lo, hi)` in one function, which loops forever or skips an element.
* `mid = (lo + hi) / 2` overflowing in languages with fixed-size integers.
* Running it on unsorted data: no error, just wrong answers.
* Using `search_rotated` with duplicates: `items[lo] <= items[mid]` no longer proves the left
  half is sorted.
