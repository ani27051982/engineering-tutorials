"""Modular exponentiation by repeated squaring.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

#: Largest modulus accepted: ``(MAX_MOD - 1)^2 < 2^53``, so every product stays exact even
#: in languages whose numbers are doubles (R, JavaScript). Python itself has no limit.
MAX_MOD = 94_906_265


def fast_power(base: int, exp: int, mod: int) -> int:
    """Return ``base ** exp % mod`` in ``[0, mod)`` by square-and-multiply.

    Read ``exp`` in binary: ``base^13 = base^8 * base^4 * base^1`` (13 = 1101b). Keep
    squaring ``b`` (``base^1, base^2, base^4, ...``) and multiply it into the result
    whenever the current bit of ``exp`` is 1. Reducing mod ``mod`` after every product
    keeps the numbers small.

    * A negative base is normalised into ``[0, mod)`` first (Python's ``%`` already does;
      elsewhere use ``((base % mod) + mod) % mod``).
    * ``exp == 0`` gives ``1 % mod``: so ``0^0 = 1``, and anything mod 1 is 0.

    Raises:
        ValueError: if ``exp < 0``, ``mod < 1`` or ``mod > MAX_MOD``.

    Complexity: O(log exp) multiplications, O(1) space. (Python's built-in
    ``pow(base, exp, mod)`` does the same.)
    """
    if exp < 0:
        raise ValueError("exponent must be non-negative")
    if not 1 <= mod <= MAX_MOD:
        raise ValueError(f"modulus must be in [1, {MAX_MOD}], got {mod}")
    result = 1 % mod
    b = base % mod
    while exp:
        if exp & 1:
            result = result * b % mod
        b = b * b % mod
        exp >>= 1
    return result


def main() -> None:
    """Raise to a power modulo m by squaring, then a negative exponent.

    Run from ``dsa/python``::

        python3 -m algorithms.math.fastpower.fast_power
    """
    print("== Fast modular exponentiation ==")
    # 3^13: 13 = 0b1101, so multiply in 3^1, 3^4 and 3^8; about log2(13) squarings.
    print(f"fast_power(3, 13, 1000) -> {fast_power(3, 13, 1000)} (3^13 = {3**13})")
    print(
        f"fast_power(2, 10**18, 1_000_007) -> {fast_power(2, 10**18, 1_000_007)} "
        f"(agrees with pow: {pow(2, 10**18, 1_000_007)})"
    )
    print(
        f"fast_power(5, 0, 7) -> {fast_power(5, 0, 7)}, fast_power(5, 3, 1) -> {fast_power(5, 3, 1)} "
        "(everything is 0 mod 1)"
    )
    try:
        fast_power(2, -1, 7)
    except ValueError as error:
        print(f"fast_power(2, -1, 7) -> error: {error}")


if __name__ == "__main__":
    main()
