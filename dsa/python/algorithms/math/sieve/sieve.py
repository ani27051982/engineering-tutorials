"""Sieve of Eratosthenes: all primes up to n.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def sieve(n: int) -> list[int]:
    """Return the primes ``<= n`` in ascending order; ``n < 2`` (negatives included) gives ``[]``.

    Start with every number marked prime, then for each prime ``p`` with ``p * p <= n``
    cross out its multiples. Crossing out starts at ``p * p``: a smaller multiple
    ``k * p`` with ``k < p`` has a prime factor smaller than ``p`` and was already crossed
    out. For the same reason the outer loop can stop at ``sqrt(n)``.

    The ``n < 2`` check comes first, so no list is allocated for negative ``n``.

    Complexity: O(n log log n) time, O(n) space.
    """
    if n < 2:
        return []
    is_prime = [True] * (n + 1)  # n + 1 entries: index n itself is a candidate
    is_prime[0] = is_prime[1] = False
    p = 2
    while p * p <= n:
        if is_prime[p]:
            for multiple in range(p * p, n + 1, p):
                is_prime[multiple] = False
        p += 1
    return [i for i, prime in enumerate(is_prime) if prime]


def main() -> None:
    """List primes with the sieve of Eratosthenes, including tiny limits, then a non-integer limit.

    Run from ``dsa/python``::

        python3 -m algorithms.math.sieve.sieve
    """
    print("== Sieve of Eratosthenes ==")
    # Crossing out starts at p * p: smaller multiples were already crossed out by smaller primes.
    print(f"sieve(30) -> {sieve(30)}")
    print(f"len(sieve(10000)) -> {len(sieve(10000))}")
    print(f"sieve(2) -> {sieve(2)}, sieve(1) -> {sieve(1)}, sieve(-5) -> {sieve(-5)}")
    try:
        sieve(10.5)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"sieve(10.5) -> error: {error}")


if __name__ == "__main__":
    main()
