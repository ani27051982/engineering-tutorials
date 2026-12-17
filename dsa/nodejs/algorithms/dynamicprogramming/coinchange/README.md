# Coin change (fewest coins)

Given coin values (unlimited supply of each) and an amount, find the minimum
number of coins that sum to the amount, or `-1` if impossible.

File: [`coin-change.js`](coin-change.js) · API: `coinChange(coins, amount)` → count or `-1`

## How it works
1. `best[x]` = fewest coins for amount `x`; `best[0] = 0`, everything else "infinity" (`amount + 1`).
2. For `x = 1 .. amount`, for every coin `c <= x`: `best[x] = min(best[x], best[x - c] + 1)`.
3. If `best[amount]` is still "infinity", return `-1`.

`amount + 1` works as infinity because no solution needs more than `amount` coins (each coin is >= 1).

## Complexity
Time O(amount * coins.length), space O(amount).

## When to use it
- Making change, minimum number of steps/jumps with fixed step sizes, any
  "unbounded items, minimise the count" problem.

## Usage
```js
import { coinChange } from './coin-change.js';

coinChange([1, 3, 4], 6);   // 2 (3 + 3); greedy would give 3 (4 + 1 + 1)
coinChange([2], 3);         // -1
```

## Common mistakes
- Greedy "largest coin first": optimal only for special coin systems (like 1, 5, 10, 25).
- Using `Infinity + 1` comparisons carelessly or returning the sentinel instead of `-1`.
- Confusing it with "number of ways to make change" (a different recurrence that sums instead of minimising).
- Invalid input: a 0 or negative coin, or a negative amount, throws `RangeError`.

## How to run
`coin-change.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/coinchange/coin-change.js
```
