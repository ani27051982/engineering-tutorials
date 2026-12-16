# Two pointers (Rust)

`pair_sum`, `remove_duplicates`, `is_palindrome` and `max_area` in [`mod.rs`](mod.rs).

## Concept

Keep two indices and move them based on what you see. Each move rules out candidates for good,
so a problem that looks like "try every pair" (O(n²)) becomes O(n). It needs structure: sorted
input, or a symmetry such as a palindrome.

* `pair_sum`: start at both ends of a sorted slice. Sum too small → move left pointer right;
  too big → move right pointer left.
* `remove_duplicates`: a write pointer trails a read pointer and keeps a value only when it
  differs from the last kept one.
* `is_palindrome`: compare from both ends inward, skipping non-alphanumerics.
* `max_area` (container with most water): always move the **shorter** wall, because moving the
  taller one can only lose width without raising the limiting height.

## When to use it

Sorted arrays (pair/triplet sums, merging, de-duplication), palindromes, partitioning, and
"shrink a window from both sides" problems.

## Complexity

| Function | Time | Extra space |
|---|---|---|
| `pair_sum` | O(n) | O(1) |
| `remove_duplicates` | O(n) | O(n) (returns a new `Vec`) |
| `is_palindrome` | O(n) | O(n) (filtered bytes) |
| `max_area` | O(n) | O(1) |

## API

```rust
pub fn pair_sum(sorted: &[i64], target: i64) -> Option<(usize, usize)>; // fixtures: [i, j] or []
pub fn remove_duplicates<T: PartialEq + Clone>(sorted: &[T]) -> Vec<T>;
pub fn is_palindrome(text: &str) -> bool;  // ASCII letters/digits only, case-insensitive
pub fn max_area(heights: &[u64]) -> u64;
```

## Usage

```rust
use dsa::algorithms::twopointers::*;

assert_eq!(pair_sum(&[1, 2, 4, 7, 11, 15], 15), Some((2, 4)));
assert_eq!(remove_duplicates(&[1, 1, 2, 3, 3]), vec![1, 2, 3]);
assert!(is_palindrome("No 'x' in Nixon"));
assert_eq!(max_area(&[1, 8, 6, 2, 5, 4, 8, 3, 7]), 49);
```

## Common mistakes

* Running `pair_sum` on unsorted input: the pointer moves are no longer safe.
* Letting the pointers meet (`i <= j`), which pairs an element with itself.
* `sorted.len() - 1` on an empty slice underflows `usize`; check for empty first.
* Overflow in `a[i] + a[j]`; this version widens to `i128`.
* In `max_area`, moving the taller wall, which can skip the optimum.
* Slicing a `&str` by byte index around non-ASCII characters; this version filters to ASCII
  bytes first, so byte indexing is safe.
