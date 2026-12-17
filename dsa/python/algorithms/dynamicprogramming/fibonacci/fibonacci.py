"""Fibonacci numbers, the smallest dynamic-programming example, shown both ways.

* **top-down (memoised)**: write the natural recursion, cache each result.
* **bottom-up (tabulated)**: start from the smallest sub-problems and build up.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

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
    """Return F(n). Uses the bottom-up version: no recursion-depth limit.

    Raises:
        ValueError: if ``n`` is negative.

    Complexity: O(n) time, O(1) space.
    """
    return fibonacci_bottom_up(n)
