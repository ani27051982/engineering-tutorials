# Two pointers

## Concept
Keep two indexes and move them by a rule that provably never skips the answer,
turning an O(n²) "check every pair" into a single O(n) pass.

* **Opposite ends** (`i` from the left, `j` from the right, moving inward):
  `pair_sum`, `is_palindrome`, `max_area`.
* **Slow/fast** (both moving right): `remove_duplicates`.

| Function | Returns | Time | Space |
|---|---|---|---|
| `pair_sum(sorted, target)` | `[i, j]` with `i < j`, or `[]` | O(n) | O(1) |
| `remove_duplicates(sorted)` | new list, each value once | O(n) | O(n) result |
| `is_palindrome(text)` | `bool`, ASCII letters/digits only, case-insensitive | O(n) | O(1) |
| `max_area(heights)` | largest `(j - i) * min(h[i], h[j])` | O(n) | O(1) |

## Why the moves are safe
* `pair_sum`: if `a[i] + a[j] < target`, then `a[i]` plus anything at or left of `j`
  is also too small, so `i` can never be in an answer: move `i` right. Symmetric for `j`.
* `max_area`: the area is limited by the shorter wall. Moving the taller wall
  inward only shrinks the width, so always move the shorter one.

The loop in `pair_sum` is exactly the reference loop, so all languages return the
same pair when several pairs qualify.

## When to use it
Sorted arrays, pairs/triplets with a target sum, palindromes, partitioning,
merging, sliding windows.

## Usage
```python
from algorithms.twopointers import is_palindrome, max_area, pair_sum, remove_duplicates

assert pair_sum([1, 2, 4, 7, 11, 15], 15) == [2, 4]
assert remove_duplicates([0, 0, 1, 1, 2]) == [0, 1, 2]
assert is_palindrome("A man, a plan, a canal: Panama")
assert max_area([1, 8, 6, 2, 5, 4, 8, 3, 7]) == 49
```

## Common mistakes
* Using `pair_sum` on unsorted input: the reasoning above no longer holds.
* `while i <= j` in `pair_sum` pairs an element with itself.
* `str.isalnum()` alone accepts non-ASCII letters such as `é`; the shared spec counts ASCII only.
* Moving the taller wall in `max_area`, which can skip the best container.
* Mutating the input in `remove_duplicates` when a new list is promised.
