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


def main() -> None:
    """Compare memoised and bottom-up Fibonacci, show a large n, then the negative-n error.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.fibonacci.fibonacci
    """
    print("== Fibonacci ==")
    print(f"fibonacci(0..10) -> {[fibonacci(n) for n in range(11)]}")
    # Both versions solve each subproblem once: O(n) instead of the naive O(2^n).
    print(
        f"fibonacci_memo(30) -> {fibonacci_memo(30)}, fibonacci_bottom_up(30) -> {fibonacci_bottom_up(30)}"
    )
    # Bottom-up uses no recursion, so even n = 5000 is fine (Python ints never overflow).
    print(f"fibonacci(5000) has {len(str(fibonacci(5000)))} digits")
    try:
        fibonacci(-1)
    except ValueError as error:
        print(f"fibonacci(-1) -> error: {error}")


if __name__ == "__main__":
    main()
