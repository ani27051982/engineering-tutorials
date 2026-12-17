"""Population count with Kernighan's trick.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

#: Inputs must fit in a non-negative 32-bit signed integer (the same range in every language).
LIMIT = 2**31


def count_set_bits(n: int) -> int:
    """Return the number of 1 bits in ``n`` (its population count), for ``0 <= n < 2^31``.

    Kernighan's trick: ``n & (n - 1)`` clears the lowest set bit, because subtracting 1
    flips that bit and every 0 below it. The loop therefore runs once per set bit, not
    once per bit position.

    The range is checked first. A negative number has infinitely many 1 bits in Python
    (two's complement extends forever), so the loop would never end; in fixed-width
    languages an arithmetic right shift has the same problem.

    Raises:
        ValueError: if ``n < 0`` or ``n >= 2^31``.

    Complexity: O(number of set bits) <= O(31) time, O(1) space.
    """
    if not 0 <= n < LIMIT:
        raise ValueError(f"n must be in [0, 2^31), got {n}")
    count = 0
    while n:
        n &= n - 1  # drop the lowest set bit
        count += 1
    return count
