# Sliding window

Keep a contiguous window `[left, right)` and slide it, updating the answer incrementally instead of recomputing it for every window.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [maxsumsubarray](maxsumsubarray/README.md) | ready | `max_sum_subarray(nums, k)`: maximum sum of a window of fixed size k | O(n) | O(1) |
| [longestsubstringwithoutrepeats](longestsubstringwithoutrepeats/README.md) | ready | `longest_substring_without_repeats(s)`: leftmost longest window of distinct characters | O(n) | O(alphabet) |
| [minimumwindowsubstring](minimumwindowsubstring/README.md) | ready | `minimum_window_substring(s, t)`: shortest window of s containing t with counts | O(n + m) | O(alphabet) |

## Usage
```python
from algorithms.slidingwindow.maxsumsubarray import max_sum_subarray
from algorithms.slidingwindow.minimumwindowsubstring import minimum_window_substring

assert max_sum_subarray([2, 1, 5, 1, 3, 2], 3) == 9
assert minimum_window_substring("ADOBECODEBANC", "ABC") == "BANC"
```
