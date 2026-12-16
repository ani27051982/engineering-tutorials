# Dynamic programming (R)

File: [`dynamic_programming.R`](dynamic_programming.R) · functions
`fibonacci`, `fibonacci_memo`, `fibonacci_bottom_up`, `coin_change`, `lcs`,
`knapsack`

## Concept
Dynamic programming solves a problem by combining answers to overlapping
sub-problems, each computed once.

* **Top-down (memoization):** write the natural recursion and cache results
  (`fibonacci_memo` caches in an environment).
* **Bottom-up (tabulation):** fill a table from the smallest sub-problem up
  (`fibonacci_bottom_up`, `coin_change`, `lcs`, `knapsack`).

Recurrences used here:
* `fib(n) = fib(n-1) + fib(n-2)`, `fib(0) = 0`, `fib(1) = 1`
* `coins(x) = 1 + min over c ≤ x of coins(x - c)`, `coins(0) = 0`
* `lcs(i, j) = lcs(i-1, j-1) + 1` if the characters match, else `max(lcs(i-1, j), lcs(i, j-1))`
* knapsack: for each item, for capacity `c` from high to low,
  `best(c) = max(best(c), best(c - w) + v)`

## When to use
When a brute-force recursion recomputes the same sub-problems (overlapping
sub-problems) and the best answer is built from best sub-answers (optimal
substructure).

## Complexity
| Function | Time | Space |
|---|---|---|
| `fibonacci_memo(n)` | O(n) | O(n) (memo + recursion depth n) |
| `fibonacci_bottom_up(n)` | O(n) | O(1) |
| `coin_change(coins, amount)` | O(amount · #coins) | O(amount) |
| `lcs(a, b)` | O(|a| · |b|) | O(|a| · |b|) |
| `knapsack(w, v, capacity)` | O(n · capacity) | O(capacity) |

## API
| Function | Returns |
|---|---|
| `fibonacci(n)` (bottom-up), `fibonacci_memo(n)`, `fibonacci_bottom_up(n)` | double |
| `coin_change(coins, amount)` | fewest coins or `-1` |
| `lcs(a, b)` | length of the longest common subsequence of two strings |
| `knapsack(weights, values, capacity)` | best total value, each item at most once |

## Usage
```r
source("load_all.R")
fibonacci(70)                         # 190392490709135 (exact)
coin_change(c(1, 3, 4), 6)            # 2 (3 + 3; greedy would give 3 coins)
lcs("AGGTAB", "GXTXAYB")              # 4
knapsack(c(1, 3, 4, 5), c(1, 4, 5, 7), 7)  # 9
```

## R notes
* R integers are 32-bit and overflow to `NA` past 2,147,483,647. Results are
  doubles, which are exact for whole numbers up to 2^53; `fib(70)` fits, `fib(79)` does not.
* `fibonacci_memo` recurses n deep, so keep n small (R's C stack is shallow);
  `fibonacci_bottom_up` has no such limit.

## Common mistakes
* Greedy coin change (largest coin first) is wrong for coin sets like `1, 3, 4`.
* Iterating knapsack capacity upwards: each item can then be taken many times.
* Off-by-one between table index and sub-problem size (`dp[x + 1]` answers amount `x`).
* Recomputing in plain recursion: `fib(40)` takes about 300 million calls.
