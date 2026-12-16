# Dynamic programming

Dynamic programming (DP) applies when a problem has **optimal substructure** (the
answer is built from answers to smaller sub-problems) and **overlapping
sub-problems** (the same smaller problem appears again and again). Solve each
sub-problem once and store it.

- **Top-down (memoization)**: write the natural recursion, add a cache.
- **Bottom-up (tabulation)**: fill a table from the base cases upward. No recursion.

File: [`dynamic-programming.js`](dynamic-programming.js)

| Function | Recurrence | Time | Space |
|---|---|---|---|
| `fibonacciMemo(n)` | `f(n) = f(n-1) + f(n-2)`, cached | O(n) | O(n) |
| `fibonacciBottomUp(n)` (= `fibonacci`) | same, keep two values | O(n) | O(1) |
| `coinChange(coins, amount)` | `best[x] = 1 + min(best[x - c])`, `-1` if impossible | O(amount * coins) | O(amount) |
| `lcs(a, b)` | match: diagonal + 1, else max(up, left) | O(\|a\| * \|b\|) | O(\|a\| * \|b\|) |
| `knapsack(weights, values, capacity)` | 0/1: `best[c] = max(best[c], best[c - w] + v)`, capacity descending | O(n * capacity) | O(capacity) |

Fibonacci accepts `0 <= n <= 78`: fib(78) is the largest value a JavaScript
`number` holds exactly (fib(79) > 2^53). Use `BigInt` beyond that. Invalid
arguments throw `RangeError`.

## Usage

```js
import { fibonacci, coinChange, lcs, knapsack } from './dynamic-programming.js';

fibonacci(70);                               // 190392490709135
coinChange([1, 3, 4], 6);                    // 2 (3 + 3), greedy would say 3
lcs('AGGTAB', 'GXTXAYB');                    // 4 ("GTAB")
knapsack([1, 3, 4, 5], [1, 4, 5, 7], 7);     // 9
```

## Common mistakes
- Greedy coin change ("take the biggest coin"): wrong for coins like [1, 3, 4].
- 0/1 knapsack with a 1-D table scanned upward: each item can be used repeatedly.
- Plain recursive Fibonacci: O(phi^n); fib(50) takes minutes.
- Fibonacci in floating point beyond fib(78): silently wrong last digits.
