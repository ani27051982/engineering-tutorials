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


def main() -> None:
    """Test for powers of two with one AND, including zero and negatives, then a non-integer.

    Run from ``dsa/python``::

        python3 -m algorithms.bitmanipulation.poweroftwo.power_of_two
    """
    print("== Power of two ==")
    # A power of two has exactly one 1 bit, so n & (n - 1) clears it to 0.
    for n in (1, 2, 16, 1024, 6, 12):
        print(f"is_power_of_two({n}) -> {is_power_of_two(n)}")
    # Edge cases: 0 & -1 is 0 too, so the n > 0 check is what rejects zero and negatives.
    print(f"is_power_of_two(0) -> {is_power_of_two(0)}, is_power_of_two(-8) -> {is_power_of_two(-8)}")
    try:
        is_power_of_two(2.0)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"is_power_of_two(2.0) -> error: {error}")


if __name__ == "__main__":
    main()
