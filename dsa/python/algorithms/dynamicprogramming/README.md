# Dynamic programming

Dynamic programming solves a problem by combining answers to **overlapping
sub-problems**, computing each one only once: top-down with a cache
(memoisation) or bottom-up by filling a table (tabulation).

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [fibonacci](fibonacci/README.md) | ready | `fibonacci`, `fibonacci_memo`, `fibonacci_bottom_up`: both DP styles side by side | O(n) | O(1) bottom-up, O(n) memo |
| [knapsack](knapsack/README.md) | ready | `knapsack(weights, values, capacity)`: 0/1 knapsack, one row, capacities downward | O(n · W) | O(W) |
| [longestcommonsubsequence](longestcommonsubsequence/README.md) | ready | `lcs(a, b)`: length of the longest common subsequence | O(n · m) | O(n · m) |
| longestincreasingsubsequence | coming | longest strictly increasing subsequence (O(n²) table, O(n log n) patience) | O(n log n) | O(n) |
| editdistance | coming | Levenshtein distance: insertions, deletions, substitutions | O(n · m) | O(n · m) |
| [coinchange](coinchange/README.md) | ready | `coin_change(coins, amount)`: fewest coins or -1 | O(amount · coins) | O(amount) |
| matrixchainmultiplication | coming | cheapest parenthesisation of a matrix product (interval DP) | O(n³) | O(n²) |

`W` = capacity; `n`, `m` = input lengths.

## Usage
```python
from algorithms.dynamicprogramming.coinchange import coin_change
from algorithms.dynamicprogramming.fibonacci import fibonacci

assert fibonacci(10) == 55
assert coin_change([1, 2, 5], 11) == 3
```
