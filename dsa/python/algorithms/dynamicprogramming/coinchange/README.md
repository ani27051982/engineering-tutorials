# Coin change (fewest coins)

## What it is
Given coin denominations (unlimited supply of each) and an amount, find the
fewest coins that sum exactly to the amount, or `-1` if impossible.

```python
coin_change(coins: Sequence[int], amount: int) -> int
```

Raises `ValueError` for a negative amount or a non-positive coin.

## How it works
1. `best[x]` = fewest coins that make amount `x`. `best[0] = 0`.
2. Initialise every other entry to `amount + 1`, a stand-in for infinity
   (no answer can need more than `amount` coins).
3. For `x = 1 .. amount`, for each coin `c <= x`:
   `best[x] = min(best[x], best[x - c] + 1)` ("use one coin `c`, then solve the rest").
4. Return `best[amount]`, or `-1` if it is still "infinity".

## Complexity
O(amount · len(coins)) time, O(amount) space.

## When to use it
* Minimum number of items to reach an exact total (coins, stamps, packet sizes).
* The same table shape counts the *number of ways* (sum instead of min, loop coins outermost).
* Greedy "largest coin first" is only correct for special coin systems.

## Usage
```python
from algorithms.dynamicprogramming.coinchange import coin_change

assert coin_change([1, 2, 5], 11) == 3   # 5 + 5 + 1
assert coin_change([2], 3) == -1
assert coin_change([1, 3, 4], 6) == 2    # 3 + 3 (greedy would give 4 + 1 + 1)
```

## Common mistakes
* Greedy coin change: wrong for `[1, 3, 4]` and amount 6.
* Using `sys.maxsize` as infinity and then adding 1 (overflow in fixed-width languages).
* Forgetting `best[0] = 0`, or returning the "infinity" value instead of `-1`.

## How to run
Run the demo in `main()` at the end of `coin_change.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.dynamicprogramming.coinchange.coin_change
```
