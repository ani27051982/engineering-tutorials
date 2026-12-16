# Two pointers (`TwoPointers`)

Keep two indices into a sequence and move them based on what you see, so each step rules out
many candidates at once. Typical shapes: two pointers moving **toward each other** from both
ends, or a **slow and a fast** pointer moving the same way. Many O(n²) "try every pair"
problems become O(n).

## Problems and complexity
| Method | Pattern | Time | Space |
|---|---|---|---|
| `pairSum(sorted, target)` | inward from both ends | O(n) | O(1) |
| `removeDuplicates(sorted)` | slow write / fast read | O(n) | O(n) output |
| `isPalindrome(text)` | inward, skipping non-alphanumerics | O(n) | O(1) |
| `maxArea(heights)` | inward, move the shorter side | O(n) | O(1) |

## API
| Method | Returns |
|---|---|
| `pairSum(sorted, target)` | `[i, j]` with `i < j` and `sorted[i] + sorted[j] == target`, or `[]` |
| `removeDuplicates(sorted)` | new list with each value once |
| `isPalindrome(text)` | ASCII letters and digits only, case-insensitive; `""` is a palindrome |
| `maxArea(heights)` | largest `(j - i) * min(h[i], h[j])`, `0` for fewer than two lines |

## Usage
```java
TwoPointers.pairSum(List.of(1, 2, 4, 7, 11, 15), 15); // [2, 4]  (4 + 11)
TwoPointers.removeDuplicates(List.of(1, 1, 2));         // [1, 2]
TwoPointers.isPalindrome("No 'x' in Nixon");            // true
TwoPointers.maxArea(List.of(1, 8, 6, 2, 5, 4, 8, 3, 7)); // 49
```

## Why moving the pointer is safe
- `pairSum`: if `a[i] + a[j] < target`, then `a[i]` plus anything at or left of `j` is also too
  small, so `i` can never be part of an answer with the remaining range: move `i` right.
- `maxArea`: the shorter line limits the height. Moving the taller line inward makes the width
  smaller and cannot raise that limit, so only moving the shorter line can find a bigger area.

## Common mistakes
- Using two pointers on unsorted input for `pairSum` (needs sorting or a hash set).
- `a[i] + a[j]` overflowing `int` for large values; sum in a `long`.
- `Character.isLetterOrDigit` accepts non-ASCII letters; the contract here is ASCII only.
- Moving the taller line in `maxArea`.
