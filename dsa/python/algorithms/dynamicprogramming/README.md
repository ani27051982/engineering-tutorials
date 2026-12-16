# Dynamic programming

Dynamic programming solves a problem by combining answers to **overlapping
sub-problems**, computing each one only once: top-down with a cache
(memoisation) or bottom-up by filling a table (tabulation).

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [fibonacci](fibonacci/README.md) | ready | `fibonacci`, `fibonacci_memo`, `fibonacci_bottom_up`: both DP styles side by side | O(n) | O(1) bottom-up, O(n) memo |
| [knapsack](knapsack/README.md) | ready | `knapsack(weights, values, capacity)`: 0/1 knapsack, one row, capacities downward | O(n · W) | O(W) |
| [longestcommonsubsequence](longestcommonsubsequence/README.md) | ready | `lcs(a, b)`: length of the longest common subsequence | O(n · m) | O(n · m) |
| [longestincreasingsubsequence](longestincreasingsubsequence/README.md) | ready | `lis_length(nums)` by patience sorting, `lis_sequence(nums)` the canonical LIS | O(n log n) length, O(n²) sequence | O(n) |
| [editdistance](editdistance/README.md) | ready | `edit_distance(a, b)`: Levenshtein distance, two rows | O(n · m) | O(m) |
| [coinchange](coinchange/README.md) | ready | `coin_change(coins, amount)`: fewest coins or -1 | O(amount · coins) | O(amount) |
| [matrixchainmultiplication](matrixchainmultiplication/README.md) | ready | `matrix_chain(dims)`: cheapest bracketing (interval DP), smallest split on ties | O(n³) | O(n²) |

`W` = capacity; `n`, `m` = input lengths.

## Usage
```python
from algorithms.dynamicprogramming.coinchange import coin_change
from algorithms.dynamicprogramming.editdistance import edit_distance
from algorithms.dynamicprogramming.fibonacci import fibonacci
from algorithms.dynamicprogramming.longestincreasingsubsequence import lis_length

assert fibonacci(10) == 55
assert coin_change([1, 2, 5], 11) == 3
assert edit_distance("kitten", "sitting") == 3
assert lis_length([10, 9, 2, 5, 3, 7, 101, 18]) == 4
```
