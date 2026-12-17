"""Power-of-two test with a single bit trick.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def is_power_of_two(n: int) -> bool:
    """Return True if ``n`` is a positive power of two (1, 2, 4, 8, ...).

    A power of two has exactly one set bit. ``n - 1`` flips that bit and sets every bit
    below it, so ``n & (n - 1) == 0`` exactly for powers of two **and for 0**; hence the
    ``n > 0`` check, done first (negative numbers and 0 are never powers of two).

    In Python ``&`` binds tighter than ``==``, so ``n & (n - 1) == 0`` means
    ``(n & (n - 1)) == 0``. In C, Java, JS and Go-style precedence it does NOT, and the
    parentheses are required.

    Complexity: O(1).
    """
    return n > 0 and (n & (n - 1)) == 0
