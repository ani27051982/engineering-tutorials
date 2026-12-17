# Coin change, fewest coins (Go)

Package `tutorials/dsa/algorithms/dynamicprogramming/coinchange`, file `coin_change.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/dynamicprogramming/coinchange/demo
```

## What it is

Given coin denominations (unlimited copies of each) and an amount, find the
fewest coins that add up to the amount, or -1 if it cannot be made.

## How it works

1. `dp[x]` = fewest coins that make `x`. `dp[0] = 0`.
2. For `x = 1..amount`: `dp[x] = 1 + min(dp[x - c])` over coins `c` with
   `0 < c <= x`. Start from "infinity" = `amount + 1` (no answer can use
   more than `amount` coins of value >= 1).
3. If `dp[amount]` is still infinity, return -1.

Non-positive denominations are ignored; a negative amount returns -1.

## Complexity

O(amount * len(coins)) time, O(amount) space.

## When to use it

Making change, minimum number of steps/items to reach a total, any
"unbounded" combination problem. For "how many ways" instead of "fewest
coins", swap `min` for `+` and loop coins in the outer loop.

## API

```go
func CoinChange(coins []int, amount int) int // -1 if impossible
```

## Usage

```go
coinchange.CoinChange([]int{1, 5, 10, 25}, 63) // 6
coinchange.CoinChange([]int{1, 3, 4}, 6)       // 2 (3+3)
```

## Common mistakes

* **Greedy (largest coin first)**: correct for US coins but wrong for
  `{1, 3, 4}` and amount 6 (4+1+1 instead of 3+3).
* **Using MaxInt as infinity** and then adding 1 to it (overflow).
* **Forgetting `dp[0] = 0`**, so nothing can ever be built.
