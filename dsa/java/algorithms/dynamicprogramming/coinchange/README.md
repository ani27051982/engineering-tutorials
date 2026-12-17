# Coin change (`CoinChange`)

The fewest coins that add up to an amount, using unlimited coins of each denomination, or `-1`
if the amount cannot be made.

## How it works
1. `dp[x]` = fewest coins that make amount `x`. `dp[0] = 0`; every other entry starts at
   "infinity", here `amount + 1` (no answer can need more than `amount` coins).
2. For `x = 1 .. amount`, for each coin `c <= x`: `dp[x] = min(dp[x], dp[x - c] + 1)`.
   (Use coin `c` last; the rest is the already solved smaller amount `x - c`.)
3. If `dp[amount]` is still "infinity", return `-1`.

## Complexity
| Time | Space |
|---|---|
| O(amount · coins) | O(amount) |

## When to use it
- Making change, minimum number of steps where each step has a fixed size, any "unbounded
  knapsack" minimisation.
- Greedy (largest coin first) only works for special coin systems such as {1, 5, 10, 25}.

## Usage
```java
import algorithms.dynamicprogramming.coinchange.CoinChange;

CoinChange.coinChange(new int[] {1, 2, 5}, 11); // 3 (5 + 5 + 1)
CoinChange.coinChange(new int[] {1, 3, 4}, 6);  // 2 (3 + 3; greedy would say 4 + 1 + 1)
CoinChange.coinChange(new int[] {2}, 3);        // -1
```
A negative amount or a non-positive coin throws `IllegalArgumentException`.

## Common mistakes
- Assuming greedy works for any coin set.
- Using `Integer.MAX_VALUE` as infinity and then adding 1 (overflow to a negative number).
- Confusing it with "number of ways to make change", a different DP (sum instead of min, and the
  loop order matters there).

## How to run
`CoinChange` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.dynamicprogramming.coinchange.CoinChange
# or, without make:
mvn -q compile && java -cp target/classes algorithms.dynamicprogramming.coinchange.CoinChange
```
