# Greedy algorithms

Build the answer one locally best choice at a time, never undoing a choice. Each lesson shows why its greedy rule is safe (an exchange argument).

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [activityselection](activityselection/README.md) | ready | `activity_selection(activities)`: most non-overlapping intervals, earliest finish first | O(n log n) | O(n) |
| [fractionalknapsack](fractionalknapsack/README.md) | ready | `fractional_knapsack(weights, values, capacity)`: best value per weight first, items may be split | O(n log n) | O(n) |
| [huffmancoding](huffmancoding/README.md) | ready | `huffman_codes(freqs)`, `huffman_total_bits(freqs)`: merge the two rarest trees, canonical tie-break | O(n log n) | O(n) |
| [jobsequencing](jobsequencing/README.md) | ready | `job_sequencing(jobs)`: most profitable first, each in the latest free slot | O(n log n + n · D) (O(n log n) with union-find) | O(n + D) |

`D` = largest deadline.

## Usage
```python
from algorithms.greedy.activityselection import activity_selection
from algorithms.greedy.fractionalknapsack import fractional_knapsack

assert activity_selection([[1, 4], [3, 5], [0, 6], [5, 7], [8, 9]]) == [0, 3, 4]
assert fractional_knapsack([10, 20, 30], [60, 100, 120], 50) == 240.0
```
