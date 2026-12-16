# Searching (Rust)

Five functions in [`mod.rs`](mod.rs).

## Concept

* **Linear search** checks every element: works on anything, O(n).
* **Binary search** needs sorted input and halves the candidate range each step: O(log n).
  This lesson uses a single half-open interval `[lo, hi)` everywhere: loop while it is
  non-empty, and make every branch shrink it. That removes most off-by-one bugs.
* `lower_bound(a, t)` is the first index with `a[i] >= t` (where `t` would be inserted).
  `binary_search` is built on it, so it returns the **leftmost** match among duplicates
  (`slice::binary_search` in std may return any of them).
* `search_rotated` finds a value in a rotated sorted array (`[4, 5, 6, 1, 2, 3]`): one half
  of the range is always in order, so check whether the target lies in that half.
* `integer_sqrt` is **binary search on the answer**: the predicate `r * r <= n` is true then
  false as `r` grows, which is all binary search needs, even without an array.

## When to use it

Linear search for small or unsorted data. Binary search / lower bound whenever data is sorted
and you search more than once. "Binary search on the answer" whenever a yes/no question is
monotonic in a number (minimum capacity, smallest feasible time, …).

## Complexity

| Function | Precondition | Time |
|---|---|---|
| `linear_search` | none | O(n) |
| `lower_bound`, `binary_search` | sorted ascending | O(log n) |
| `search_rotated` | rotated sorted, distinct | O(log n) |
| `integer_sqrt` | none | O(log n) (32 steps) |

All use O(1) extra space.

## API

```rust
pub fn linear_search<T: PartialEq>(items: &[T], target: &T) -> Option<usize>;
pub fn lower_bound<T: Ord>(items: &[T], target: &T) -> usize;
pub fn binary_search<T: Ord>(items: &[T], target: &T) -> Option<usize>; // leftmost
pub fn search_rotated<T: Ord>(items: &[T], target: &T) -> Option<usize>;
pub fn integer_sqrt(n: u64) -> u64;
```

The fixtures write "not found" as `-1`; Rust returns `None`.

## Usage

```rust
use dsa::algorithms::searching::{binary_search, lower_bound, integer_sqrt};

let a = [1, 2, 2, 2, 3];
assert_eq!(binary_search(&a, &2), Some(1));
assert_eq!(lower_bound(&a, &4), 5);
assert_eq!(integer_sqrt(99), 9);
```

## Common mistakes

* Returning as soon as `a[mid] == target`: that finds *a* match, not the leftmost one
  (guarded by `binary_search_returns_leftmost_duplicate_not_any_match`).
* Mixing closed `[lo, hi]` and half-open `[lo, hi)` intervals in one function.
* `mid = (lo + hi) / 2` overflowing; `lo + (hi - lo) / 2` cannot.
* `mid * mid` overflowing in `integer_sqrt`; compare in `u128`.
* Running binary search on unsorted data: no error, just wrong answers.
