# Dynamic programming (`DynamicProgramming`)

Dynamic programming (DP) solves a problem by combining answers to smaller versions of the same
problem, storing each answer so it is computed once. It applies when there are **overlapping
subproblems** and **optimal substructure**.

Two styles, both shown for Fibonacci:
- **Top-down / memoisation** (`fibonacciMemo`): write the natural recursion, cache results.
- **Bottom-up / tabulation** (`fibonacciBottomUp`): fill answers from the smallest case upward;
  no recursion, and often only the last few values need to be kept.

## Problems and complexity
| Method | Recurrence | Time | Space |
|---|---|---|---|
| `fibonacciMemo(n)` | F(n) = F(n-1) + F(n-2) | O(n) | O(n) |
| `fibonacciBottomUp(n)` | same, two variables | O(n) | O(1) |
| `coinChange(coins, amount)` | dp[x] = 1 + min dp[x - c] | O(amount · coins) | O(amount) |
| `lcs(a, b)` | match: dp[i-1][j-1]+1, else max(dp[i-1][j], dp[i][j-1]) | O(\|a\|·\|b\|) | O(\|a\|·\|b\|) |
| `knapsack(w, v, cap)` | dp[c] = max(dp[c], dp[c - w] + v), c descending | O(n · cap) | O(cap) |

## API notes
- Fibonacci accepts `0 <= n <= 92` (F(92) is the largest that fits in a `long`); otherwise
  `IllegalArgumentException`. Values are exact; never compute them with `double`.
- `coinChange` returns the fewest coins or `-1` if impossible; coins must be positive.
- `knapsack` is 0/1 (each item at most once); mismatched lengths or negatives throw.

## Usage
```java
DynamicProgramming.fibonacciBottomUp(70);                   // 190392490709135
DynamicProgramming.coinChange(new int[] {1, 3, 4}, 6);      // 2 (3 + 3)
DynamicProgramming.lcs("AGGTAB", "GXTXAYB");                // 4 ("GTAB")
DynamicProgramming.knapsack(new int[] {1, 3, 4, 5}, new int[] {1, 4, 5, 7}, 7); // 9
```

## Common mistakes
- Greedy coin change (largest coin first) is wrong for coins like {1, 3, 4}.
- In 1-D knapsack, looping capacity *upwards* lets an item be used many times (that is the
  unbounded knapsack).
- Using `Integer.MAX_VALUE` as "infinity" and then adding 1 (overflow); `amount + 1` is safe.
- Memoising with a sentinel that can be a real answer (here `-1` is safe because F(n) ≥ 0).
