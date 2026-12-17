# Coin change (R)

File: [`coin_change.R`](coin_change.R) · function `coin_change(coins, amount)`

## What it is
The fewest coins that add up to `amount`, with an unlimited supply of each
coin value, or `-1` when the amount cannot be made.

## How it works
1. `dp[x]` = fewest coins for amount `x`; `dp[0] = 0`, every other entry
   starts at "unreachable" (`amount + 1`, more than any real answer).
2. For `x = 1..amount` and every coin `c <= x`:
   `dp[x] = min(dp[x], dp[x - c] + 1)`.
3. If `dp[amount]` is still unreachable, return `-1`.

## Complexity
O(amount · number of coins) time, O(amount) space.

## When to use it
Making change, minimum number of steps/pieces to reach a total, and as the
model for "unbounded" DP where each item can be used again.

## API
`coin_change(coins, amount)`: fewest coins or `-1`. Coins must be positive
whole numbers and `amount` a non-negative whole number
(`tutorial_value_error` otherwise).

## Usage
```r
source("load_all.R")
coin_change(c(1, 2, 5), 11)   # 3 (5 + 5 + 1)
coin_change(c(1, 3, 4), 6)    # 2 (3 + 3)
coin_change(c(2), 3)          # -1
```

## Common mistakes
* Greedy (largest coin first) is wrong for sets like `1, 3, 4`: it gives
  4 + 1 + 1 for 6 instead of 3 + 3.
* Using `Inf` and then `Inf + 1` comparisons with integers, or forgetting to
  map "unreachable" back to `-1`.
* Off-by-one between table position and amount (`dp[x + 1]` answers `x` in R).

## How to run
[`coin_change.R`](coin_change.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/dynamicprogramming/coinchange/coin_change.R
```
