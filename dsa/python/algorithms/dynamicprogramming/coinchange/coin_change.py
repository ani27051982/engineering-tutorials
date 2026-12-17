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
