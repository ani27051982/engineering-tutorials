# Divide and conquer

Split the problem into independent sub-problems, solve them recursively, combine the answers.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [mergesort](mergesort/README.md) | ready | `merge_sort_count_inversions(items)`: merge sort that counts inversions while merging | O(n log n) | O(n) |
| [quickselect](quickselect/README.md) | ready | `quickselect(items, k)`: k-th smallest (1-based) by partitioning one side only | O(n) avg, O(n²) worst | O(n) copy |
| [closestpair](closestpair/README.md) | ready | `closest_pair(points)`: squared distance of the closest pair, split by x, check a strip | O(n log n) | O(n) |
| [strassen](strassen/README.md) | ready | `strassen(a, b)`: matrix product with 7 recursive products instead of 8 | O(n^2.81) | O(n²) |

## Usage
```python
from algorithms.divideandconquer.quickselect import quickselect
from algorithms.divideandconquer.strassen import strassen

assert quickselect([3, 2, 1, 5, 6, 4], 2) == 2
assert strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]) == [[19, 22], [43, 50]]
```
