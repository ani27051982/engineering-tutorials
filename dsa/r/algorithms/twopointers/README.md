# Two pointers (R)

File: [`two_pointers.R`](two_pointers.R) · functions `pair_sum`,
`remove_duplicates`, `is_palindrome`, `max_area`

## Concept
Two indices move through the data, usually from both ends towards each
other, and each step rules out candidates that cannot be the answer. Many
"check every pair" problems (O(n²)) become a single pass (O(n)).

* **pair_sum:** in a sorted vector, if the sum is too small move the left
  pointer right, if too big move the right pointer left.
* **remove_duplicates:** a slow "write" pointer and a fast "read" pointer;
  sorted input puts duplicates next to each other.
* **is_palindrome:** compare characters from both ends, skipping anything
  that is not an ASCII letter or digit, ignoring case.
* **max_area** (container with most water): always move the shorter side,
  the only move that can lead to a bigger area.

## When to use
Sorted arrays, strings read from both ends, sliding windows, merging two
sorted sequences.

## Complexity
All four run in O(n) time. `pair_sum` and `max_area` use O(1) extra space;
`remove_duplicates` returns a new vector; `is_palindrome` splits the string
into characters (O(n)).

## API
| Function | Returns |
|---|---|
| `pair_sum(sorted, target)` | `c(i, j)` 0-based with `i < j`, or `integer(0)` |
| `remove_duplicates(sorted)` | new numeric vector of distinct values |
| `is_palindrome(text)` | `TRUE`/`FALSE`; `""` is a palindrome |
| `max_area(heights)` | largest `(j - i) * min(h[i], h[j])`, 0 for fewer than two lines |

## Usage
```r
source("load_all.R")
pair_sum(c(1, 2, 4, 7, 11, 15), 15)   # 2 4
remove_duplicates(c(0, 0, 1, 1, 2))   # 0 1 2
is_palindrome("No 'x' in Nixon")      # TRUE
max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7))  # 49
```

## Common mistakes
* Using two pointers on unsorted input for `pair_sum`: the discard rule is
  only valid when the vector is sorted.
* `while (i <= j)` in `pair_sum` pairs an element with itself.
* Moving the taller side in `max_area`.
* Locale-dependent character classes in R (`[[:alnum:]]` matches accented
  letters); the lesson uses an explicit ASCII class so all languages agree.
