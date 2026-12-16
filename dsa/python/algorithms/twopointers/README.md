# Two pointers

Keep two indexes and move them by a rule that provably never skips the answer,
turning an O(n²) "check every pair" into one O(n) pass. Two shapes: **opposite
ends** moving inward, and **slow/fast** both moving forward.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [pairsum](pairsum/README.md) | ready | `pair_sum(sorted, target)`: `[i, j]` or `[]`, opposite ends | O(n) | O(1) |
| [removeduplicates](removeduplicates/README.md) | ready | `remove_duplicates(sorted)`: new list, slow/fast | O(n) | O(n) result |
| [containerwithmostwater](containerwithmostwater/README.md) | ready | `max_area(heights)`: always move the shorter wall | O(n) | O(1) |
| [threesum](threesum/README.md) | ready | `three_sum(nums, target)`: all distinct triplets; sort, fix one, pair-sum the rest | O(n²) | O(n) sorted copy |
| [validpalindrome](validpalindrome/README.md) | ready | `is_palindrome(text)`: ASCII letters/digits only, case-insensitive | O(n) | O(1) |

## Usage
```python
from algorithms.twopointers.pairsum import pair_sum
from algorithms.twopointers.threesum import three_sum
from algorithms.twopointers.validpalindrome import is_palindrome

assert pair_sum([1, 2, 4, 7], 9) == [1, 3]
assert three_sum([-1, 0, 1, 2, -1, -4], 0) == [[-1, -1, 2], [-1, 0, 1]]
assert is_palindrome("No 'x' in Nixon")
```
