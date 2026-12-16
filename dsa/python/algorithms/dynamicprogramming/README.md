# Dynamic programming

## Concept
Dynamic programming solves a problem by combining answers to **overlapping
sub-problems**, computing each one only once. Two styles:

* **Top-down (memoisation)**: write the natural recursion and cache results
  (`fibonacci_memo` uses `functools.cache`).
* **Bottom-up (tabulation)**: fill a table from the smallest sub-problem upward
  (`fibonacci_bottom_up` and all the others). No recursion, often less memory.

| Function | Recurrence | Time | Space |
|---|---|---|---|
| `fibonacci_memo(n)` | F(n) = F(n-1) + F(n-2) | O(n) | O(n) |
| `fibonacci_bottom_up(n)` / `fibonacci(n)` | keep the last two values | O(n) | O(1) |
| `coin_change(coins, amount)` | best[x] = 1 + min(best[x - c]) | O(amount · coins) | O(amount) |
| `lcs(a, b)` | match → diagonal + 1, else max(up, left) | O(len a · len b) | O(len a · len b) |
| `knapsack(weights, values, capacity)` | best[c] = max(best[c], best[c - w] + v) | O(n · capacity) | O(capacity) |

`coin_change` returns the minimum number of coins or `-1`; `lcs` returns the
length; `knapsack` is 0/1 (each item at most once) and returns the best value.

Python ints are arbitrary precision, so `fibonacci(70) == 190392490709135` is exact.

## When to use it
When a brute-force recursion recomputes the same sub-problem many times *and* the
optimal answer is built from optimal answers of sub-problems.

## Usage
```python
from algorithms.dynamicprogramming import coin_change, fibonacci, knapsack, lcs

assert fibonacci(50) == 12586269025
assert coin_change([1, 2, 5], 11) == 3        # 5 + 5 + 1
assert lcs("AGGTAB", "GXTXAYB") == 4           # "GTAB"
assert knapsack([10, 20, 30], [60, 100, 120], 50) == 220
```

## Common mistakes
* Naive recursive Fibonacci: O(1.6^n) calls.
* Greedy coin change (`[1, 3, 4]`, amount 6: greedy gives 4+1+1, the answer is 3+3).
* Looping capacities **upward** in the one-row 0/1 knapsack: an item can then be used twice.
* Off-by-one between string indexes and table indexes in LCS (`table` has `len + 1` rows/columns).
* Deep top-down recursion in Python hits the recursion limit for large n; prefer bottom-up.
