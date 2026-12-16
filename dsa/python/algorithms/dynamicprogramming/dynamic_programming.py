"""Four dynamic-programming classics.

Dynamic programming = recursion + remembering answers to overlapping
sub-problems. Two styles:

* **top-down (memoised)**: write the natural recursion, cache each result.
* **bottom-up (tabulated)**: fill a table from the smallest sub-problem up.

``fibonacci`` is shown both ways; the others are bottom-up.
"""

from __future__ import annotations

from collections.abc import Sequence
from functools import cache


def fibonacci_memo(n: int) -> int:
    """Return F(n) (F(0)=0, F(1)=1) with top-down memoisation.

    Without the cache the recursion tree has ~1.6^n nodes; with it each F(k)
    is computed once. Recursion depth is n, so this suits moderate n only.

    Raises:
        ValueError: if ``n`` is negative.

    Complexity: O(n) time, O(n) space (cache + call stack).
    """
    if n < 0:
        raise ValueError("fibonacci is undefined for negative n")

    @cache
    def fib(k: int) -> int:
        if k < 2:
            return k
        return fib(k - 1) + fib(k - 2)

    # A fresh cache per call keeps the function pure and the memory bounded.
    return fib(n)


def fibonacci_bottom_up(n: int) -> int:
    """Return F(n) by iterating upward and keeping only the last two values.

    Raises:
        ValueError: if ``n`` is negative.

    Complexity: O(n) time, O(1) space. Python ints are arbitrary precision, so
    F(70) = 190392490709135 (and far beyond) is exact.
    """
    if n < 0:
        raise ValueError("fibonacci is undefined for negative n")
    previous, current = 0, 1  # F(0), F(1)
    for _ in range(n):
        previous, current = current, previous + current
    return previous


def fibonacci(n: int) -> int:
    """Return F(n). Uses the bottom-up version: no recursion-depth limit."""
    return fibonacci_bottom_up(n)


def coin_change(coins: Sequence[int], amount: int) -> int:
    """Return the fewest coins summing to ``amount`` (unlimited supply), or -1.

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


def lcs(a: str, b: str) -> int:
    """Return the length of the longest common subsequence of ``a`` and ``b``.

    ``table[i][j]`` = LCS of ``a[:i]`` and ``b[:j]``. If the last characters
    match, extend the diagonal; otherwise drop one character from either side.

    Complexity: O(len(a) * len(b)) time and space.
    """
    table = [[0] * (len(b) + 1) for _ in range(len(a) + 1)]
    for i in range(1, len(a) + 1):
        for j in range(1, len(b) + 1):
            if a[i - 1] == b[j - 1]:
                table[i][j] = table[i - 1][j - 1] + 1
            else:
                table[i][j] = max(table[i - 1][j], table[i][j - 1])
    return table[len(a)][len(b)]


def knapsack(weights: Sequence[int], values: Sequence[int], capacity: int) -> int:
    """Return the best total value of items fitting in ``capacity`` (each item at most once).

    One-row table: ``best[c]`` = best value with capacity ``c`` using the items
    seen so far. Capacities are visited from high to low so that ``best[c - w]``
    still refers to the previous item row; going upward would let one item be
    taken twice (that would be the *unbounded* knapsack).

    Raises:
        ValueError: if the lists differ in length, or a weight/capacity is negative.

    Complexity: O(n * capacity) time, O(capacity) space.
    """
    if len(weights) != len(values):
        raise ValueError("weights and values must have the same length")
    if capacity < 0 or any(w < 0 for w in weights):
        raise ValueError("weights and capacity must be non-negative")
    best = [0] * (capacity + 1)
    for w, v in zip(weights, values):
        for c in range(capacity, w - 1, -1):
            best[c] = max(best[c], best[c - w] + v)
    return best[capacity]
