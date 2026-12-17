"""Greatest common divisor (Euclid) and least common multiple.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def gcd(a: int, b: int) -> int:
    """Return the greatest common divisor of ``a`` and ``b``, always ``>= 0``.

    Euclid: ``gcd(a, b) = gcd(b, a mod b)``, because any common divisor of ``a`` and ``b``
    also divides ``a - q*b``, and vice versa. Stop when ``b`` is 0. Working on absolute
    values keeps the result non-negative in every language (``%`` of negatives differs).
    ``gcd(a, 0) = |a|`` and ``gcd(0, 0) = 0``.

    Complexity: O(log min(|a|, |b|)) steps (the remainders shrink at least as fast as
    Fibonacci numbers), O(1) space.
    """
    a, b = abs(a), abs(b)
    while b:
        a, b = b, a % b
    return a


def lcm(a: int, b: int) -> int:
    """Return the least common multiple of ``a`` and ``b``, always ``>= 0``; 0 if either is 0.

    ``lcm(a, b) = |a| / gcd(a, b) * |b|``. Dividing *before* multiplying keeps the
    intermediate value no larger than the result, so fixed-width languages do not
    overflow when the answer fits (``123456, 789012`` -> 8117355456, more than 32 bits).
    The 0 check also avoids dividing by ``gcd(0, 0) = 0``.

    Complexity: O(log min(|a|, |b|)), O(1) space.
    """
    if a == 0 or b == 0:
        return 0
    return abs(a) // gcd(a, b) * abs(b)
