"""Exponential (galloping) search: double a bound until it passes the target, then binary search.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<``.

    Each algorithm file repeats this small protocol on purpose, so that every
    lesson can be read on its own.
    """

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)


def exponential_search(items: Sequence[C], target: C) -> int:
    """Return the LEFTMOST index of ``target`` in sorted ``items``, or -1.

    1. ``bound = 1``; while ``bound < n`` and ``items[bound] < target``: ``bound *= 2``.
    2. Lower bound (first index with ``items[i] >= target``) over the half-open
       range ``[bound // 2, min(bound, n - 1) + 1)``.
    3. Return that index if it holds ``target``, else -1.

    Why the final range is enough: the loop last passed over ``bound // 2``
    (when ``bound > 1``), so ``items[bound // 2] < target`` and, the list being
    sorted, so is everything before it. And the loop stopped because
    ``bound >= n`` or ``items[bound] >= target``, so the leftmost copy cannot be
    after ``min(bound, n - 1)``. Index 0 is never skipped: if the loop does not
    run at all, the range is ``[0, 2)``.

    Complexity: O(log i) time where ``i`` is the answer's position (good when
    the target is near the front, or the list is unbounded); O(1) space.
    """
    n = len(items)
    if n == 0:
        return -1
    bound = 1
    while bound < n and items[bound] < target:
        bound *= 2
    lo, hi = bound // 2, min(bound, n - 1) + 1  # search [lo, hi)
    while lo < hi:
        mid = (lo + hi) // 2
        if items[mid] < target:
            lo = mid + 1
        else:
            hi = mid
    if lo < n and not target < items[lo] and not items[lo] < target:
        return lo
    return -1


def main() -> None:
    """Double the bound until it passes the target, then binary search: hits, misses, a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.searching.exponentialsearch.exponential_search
    """
    print("== Exponential search ==")
    items = list(range(0, 200, 2))
    # Probes indexes 1, 2, 4, 8 until items[bound] >= target; cost depends on the target's index.
    print(f"exponential_search(0, 2, ..., 198, 14) -> {exponential_search(items, 14)}")
    print(f"exponential_search(0, 2, ..., 198, 15) -> {exponential_search(items, 15)} (not found)")
    print(f"exponential_search([2, 2, 2], 2) -> {exponential_search([2, 2, 2], 2)} (leftmost)")
    print(f"exponential_search([], 1) -> {exponential_search([], 1)}")
    try:
        exponential_search([1, 2, 3], "2")
    except TypeError as error:
        print(f"exponential_search([1, 2, 3], '2') -> error: {error}")


if __name__ == "__main__":
    main()
