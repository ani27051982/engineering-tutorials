"""Coin change (minimum number of coins), solved bottom-up.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def coin_change(coins: Sequence[int], amount: int) -> int:
    """Return the fewest coins summing to ``amount`` (unlimited supply of each coin), or -1.

    ``best[x]`` = fewest coins for amount ``x``; ``best[x] = 1 + min(best[x - c])``.
    We use ``amount + 1`` as "infinity" because no answer can need more than
    ``amount`` coins when the smallest coin is 1.

    Raises:
        ValueError: if ``amount`` is negative or any coin is not positive.

    Complexity: O(amount * len(coins)) time, O(amount) space.
    """
    if amount < 0:
        raise ValueError("amount must be non-negative")
    if any(c <= 0 for c in coins):
        raise ValueError("coin values must be positive")
    unreachable = amount + 1
    best = [0] + [unreachable] * amount
    for x in range(1, amount + 1):
        for c in coins:
            if c <= x and best[x - c] + 1 < best[x]:
                best[x] = best[x - c] + 1
    return -1 if best[amount] > amount else best[amount]


def main() -> None:
    """Find the fewest coins for an amount, where greedy fails, then a negative amount.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.coinchange.coin_change
    """
    print("== Coin change (fewest coins) ==")
    print(f"coin_change([1, 2, 5], 11) -> {coin_change([1, 2, 5], 11)} (5 + 5 + 1)")
    # Greedy takes 4 + 1 + 1 (three coins); the DP finds 3 + 3 (two coins).
    print(f"coin_change([1, 3, 4], 6) -> {coin_change([1, 3, 4], 6)}")
    print(
        f"coin_change([2], 3) -> {coin_change([2], 3)} (impossible), "
        f"coin_change([7], 0) -> {coin_change([7], 0)}"
    )
    try:
        coin_change([1, 2], -5)
    except ValueError as error:
        print(f"coin_change([1, 2], -5) -> error: {error}")


if __name__ == "__main__":
    main()
