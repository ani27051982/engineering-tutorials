"""Binary search on the answer: search a range of candidate answers, not an array.

The technique applies whenever a yes/no predicate over candidate answers is
monotone: false, false, ..., false, true, true, ... (or the reverse). Binary
search then finds the boundary in O(log range) predicate evaluations.

Three worked examples share one template:

* :func:`integer_sqrt`: the LAST ``x`` with ``x * x <= n``;
* :func:`ship_within_days`: the FIRST capacity that ships everything in time;
* :func:`min_eating_speed`: the FIRST eating speed that finishes in time.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def integer_sqrt(n: int) -> int:
    """Return ``floor(sqrt(n))`` using binary search on the answer.

    The predicate ``x * x <= n`` is true for small ``x`` and false for large
    ``x``, so we search for the last ``x`` where it holds, without ever touching
    floating point (which loses precision for large ``n``).

    The test is written ``mid <= n // mid`` rather than ``mid * mid <= n``. In
    Python both are exact, but with 64-bit integers (Java, Go, Rust) ``mid * mid``
    overflows for ``n`` near 2^53 because ``hi`` starts at ``n + 1``; the
    division form cannot overflow and is equivalent for ``mid > 0``.

    Invariant: ``lo * lo <= n < hi * hi``; the loop shrinks ``[lo, hi)`` until
    only ``lo`` is left.

    Raises:
        ValueError: if ``n`` is negative.

    Complexity: O(log n) time, O(1) space.
    """
    if n < 0:
        raise ValueError("integer_sqrt of a negative number")
    lo, hi = 0, n + 1
    while hi - lo > 1:
        mid = (lo + hi) // 2  # mid >= 1 here, so n // mid is safe
        if mid <= n // mid:
            lo = mid
        else:
            hi = mid
    return lo


def ship_within_days(weights: Sequence[int], days: int) -> int:
    """Return the least ship capacity that ships every package, in order, within ``days`` days.

    Each day the ship loads a contiguous run of the remaining packages whose
    total weight is at most the capacity. For a candidate capacity, the greedy
    count "start a new day when ``load + w > capacity``" is the minimum number of
    days, and it can only fall as the capacity grows: the predicate
    ``days_needed(capacity) <= days`` is monotone (false ... false, true ... true).

    The answer lies in ``[max(weights), sum(weights)]``: below the heaviest
    package nothing works, and at the total everything fits in one day. Binary
    search finds the first feasible capacity in that range.

    Raises:
        ValueError: if ``weights`` is empty, a weight is not positive, or ``days < 1``.

    Complexity: O(n log(sum(weights))) time, O(1) space.
    """
    if not weights:
        raise ValueError("ship_within_days needs at least one package")
    if any(w <= 0 for w in weights):
        raise ValueError("package weights must be positive")
    if days < 1:
        raise ValueError("days must be at least 1")

    def days_needed(capacity: int) -> int:
        used, load = 1, 0
        for w in weights:
            if load + w > capacity:  # w does not fit today: it starts the next day
                used, load = used + 1, 0
            load += w
        return used

    lo, hi = max(weights), sum(weights)  # first feasible capacity is in [lo, hi]
    while lo < hi:
        mid = (lo + hi) // 2
        if days_needed(mid) <= days:
            hi = mid  # mid works: the answer is mid or smaller
        else:
            lo = mid + 1  # mid is too small
    return lo


def min_eating_speed(piles: Sequence[int], h: int) -> int:
    """Return the least integer speed ``k >= 1`` that eats every pile within ``h`` hours ("Koko").

    At speed ``k`` a pile of ``p`` bananas takes ``ceil(p / k)`` hours (one pile
    per hour at most). Total hours fall as ``k`` grows, so
    ``hours(k) <= h`` is monotone; the answer lies in ``[1, max(piles)]`` (at
    ``max(piles)`` every pile takes exactly one hour, and ``h >= len(piles)``).

    ``ceil(p / k)`` is computed as ``(p + k - 1) // k``, all in integers:
    ``math.ceil(p / k)`` goes through a float and is wrong for huge piles.

    Raises:
        ValueError: if ``piles`` is empty, a pile is not positive, or
            ``h < len(piles)`` (each pile needs at least one hour).

    Complexity: O(n log(max(piles))) time, O(1) space.
    """
    if not piles:
        raise ValueError("min_eating_speed needs at least one pile")
    if any(p <= 0 for p in piles):
        raise ValueError("piles must be positive")
    if h < len(piles):
        raise ValueError("h must be at least the number of piles")

    def hours(speed: int) -> int:
        return sum((p + speed - 1) // speed for p in piles)

    lo, hi = 1, max(piles)
    while lo < hi:
        mid = (lo + hi) // 2
        if hours(mid) <= h:
            hi = mid
        else:
            lo = mid + 1
    return lo


def main() -> None:
    """Binary search over candidate answers: integer square root, ship capacity, eating speed.

    Run from ``dsa/python``::

        python3 -m algorithms.searching.binarysearchonanswer.binary_search_on_answer
    """
    print("== Binary search on the answer ==")
    # Each problem has a monotone "is this answer good enough?" test, so the answers can be halved.
    print(
        f"integer_sqrt(10) -> {integer_sqrt(10)}, integer_sqrt(16) -> {integer_sqrt(16)}, "
        f"integer_sqrt(0) -> {integer_sqrt(0)}"
    )
    weights = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]
    print(f"ship_within_days({weights}, 5) -> {ship_within_days(weights, 5)}")
    # Edge case: one day means shipping everything at once.
    print(f"ship_within_days({weights}, 1) -> {ship_within_days(weights, 1)}")
    print(f"min_eating_speed([3, 6, 7, 11], 8) -> {min_eating_speed([3, 6, 7, 11], 8)}")
    try:
        min_eating_speed([3, 6, 7, 11], 3)
    except ValueError as error:
        print(f"min_eating_speed([3, 6, 7, 11], 3) -> error: {error}")


if __name__ == "__main__":
    main()
