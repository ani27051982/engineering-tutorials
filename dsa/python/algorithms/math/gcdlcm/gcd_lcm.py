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


def main() -> None:
    """Compute gcd with Euclid's algorithm and lcm from it: zeros, negatives, then a non-number.

    Run from ``dsa/python``::

        python3 -m algorithms.math.gcdlcm.gcd_lcm
    """
    print("== GCD and LCM ==")
    # gcd(48, 18) = gcd(18, 12) = gcd(12, 6) = gcd(6, 0) = 6
    print(f"gcd(48, 18) -> {gcd(48, 18)}, lcm(4, 6) -> {lcm(4, 6)}")
    print(f"gcd(-12, 8) -> {gcd(-12, 8)}, lcm(-4, 6) -> {lcm(-4, 6)} (always >= 0)")
    print(f"gcd(7, 0) -> {gcd(7, 0)}, gcd(0, 0) -> {gcd(0, 0)}, lcm(0, 5) -> {lcm(0, 5)}")
    try:
        gcd("12", 8)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"gcd('12', 8) -> error: {error}")


if __name__ == "__main__":
    main()
