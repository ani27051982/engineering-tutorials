# Two pointers

Keep two indexes and move them by a rule that provably never skips the answer,
turning an O(n²) "check every pair" into one O(n) pass. Two shapes: **opposite
ends** moving inward, and **slow/fast** both moving forward.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [pairsum](pairsum/README.md) | ready | `pair_sum(sorted, target)`: `[i, j]` or `[]`, opposite ends | O(n) | O(1) |
| [removeduplicates](removeduplicates/README.md) | ready | `remove_duplicates(sorted)`: new list, slow/fast | O(n) | O(n) result |
| [containerwithmostwater](containerwithmostwater/README.md) | ready | `max_area(heights)`: always move the shorter wall | O(n) | O(1) |
| threesum | coming | all unique triplets summing to a target: sort, fix one, pair-sum the rest | O(n²) | O(1) beyond output |
| [validpalindrome](validpalindrome/README.md) | ready | `is_palindrome(text)`: ASCII letters/digits only, case-insensitive | O(n) | O(1) |

## Usage
```python
from algorithms.twopointers.pairsum import pair_sum
from algorithms.twopointers.validpalindrome import is_palindrome

assert pair_sum([1, 2, 4, 7], 9) == [1, 3]
assert is_palindrome("No 'x' in Nixon")
```
