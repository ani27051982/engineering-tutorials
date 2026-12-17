"""Modular multiplicative inverse by the extended Euclidean algorithm.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def mod_inverse(a: int, m: int) -> int:
    """Return the ``x`` in ``[1, m)`` with ``a * x ≡ 1 (mod m)``.

    It exists exactly when ``gcd(a, m) == 1``. The extended Euclidean algorithm finds
    integers ``s, t`` with ``s * a + t * m = gcd(a, m)``; when the gcd is 1, reducing that
    equation mod ``m`` gives ``s * a ≡ 1``, so ``s mod m`` is the inverse.

    Invariant of the loop: ``old_r ≡ old_s * a`` and ``r ≡ s * a`` (mod ``m``). Each step
    replaces ``(old_r, r)`` by ``(r, old_r - q * r)``, exactly Euclid's remainders, and
    updates the coefficients the same way.

    ``a`` is reduced into ``[0, m)`` first, so a negative ``a`` works (``-3 mod 11`` -> 7).
    The coefficient can come out negative; the final ``% m`` normalises it.

    Raises:
        ValueError: if ``m < 2``, or ``gcd(a, m) != 1`` (no inverse; includes ``a ≡ 0``).

    Complexity: O(log m) time, O(1) space. (``pow(a, -1, m)`` is the built-in equivalent.)
    """
    if m < 2:
        raise ValueError("modulus must be >= 2")
    old_r, r = a % m, m
    old_s, s = 1, 0
    while r:
        q = old_r // r
        old_r, r = r, old_r - q * r
        old_s, s = s, old_s - q * s
    if old_r != 1:
        raise ValueError(f"{a} has no inverse modulo {m} (gcd is {old_r})")
    return old_s % m


def main() -> None:
    """Find modular inverses with the extended Euclidean algorithm, then a value with no inverse.

    Run from ``dsa/python``::

        python3 -m algorithms.math.modularinverse.modular_inverse
    """
    print("== Modular inverse ==")
    # 3 * 5 = 15 = 2 * 7 + 1, so 5 is the inverse of 3 modulo 7.
    print(f"mod_inverse(3, 7) -> {mod_inverse(3, 7)}")
    print(
        f"mod_inverse(10, 17) -> {mod_inverse(10, 17)} "
        f"(check: 10 * {mod_inverse(10, 17)} % 17 = {10 * mod_inverse(10, 17) % 17})"
    )
    print(f"mod_inverse(-3, 7) -> {mod_inverse(-3, 7)} (negative a works too)")
    # An inverse exists only when gcd(a, m) == 1.
    try:
        mod_inverse(6, 9)
    except ValueError as error:
        print(f"mod_inverse(6, 9) -> error: {error}")


if __name__ == "__main__":
    main()
