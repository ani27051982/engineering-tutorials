"""Ternary search: find the peak of a strictly unimodal list by discarding a third at a time.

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


def ternary_search(items: Sequence[C]) -> int:
    """Return the index of the maximum of a strictly unimodal list.

    Precondition: strictly increasing, then strictly decreasing; either part may
    be empty, so a strictly monotone list qualifies.

    While ``[lo, hi]`` holds more than 3 elements, look at the third-points
    ``m1 = lo + (hi - lo) // 3`` and ``m2 = hi - (hi - lo) // 3``:

    * ``items[m1] < items[m2]``: m1 is on the rising slope, so the peak is right
      of m1: ``lo = m1 + 1``.
    * otherwise m2 is on the falling slope (or both are equal, which with strict
      slopes means the peak is strictly between them): ``hi = m2 - 1``.

    Finally scan the last <= 3 elements and return the first index of the largest.

    Plateaus (equal neighbours) break the precondition: the comparison then
    cannot tell which side the peak is on. The function stays deterministic but
    may return a non-maximum, e.g. ``[0, 0, 0, 0, 0, 0, 0, 9, 0]`` gives 0.

    Raises:
        ValueError: if ``items`` is empty (there is no maximum).

    Complexity: O(log n) comparisons (log base 3/2), O(1) space.
    """
    if not items:
        raise ValueError("ternary search of an empty list")
    lo, hi = 0, len(items) - 1
    while hi - lo > 2:
        m1 = lo + (hi - lo) // 3
        m2 = hi - (hi - lo) // 3
        if items[m1] < items[m2]:
            lo = m1 + 1
        else:
            hi = m2 - 1
    best = lo
    for i in range(lo + 1, hi + 1):
        if items[best] < items[i]:
            best = i  # strict: the first index of the largest value wins
    return best


def main() -> None:
    """Find the peak of a unimodal list by discarding a third at a time, then the empty-list error.

    Run from ``dsa/python``::

        python3 -m algorithms.searching.ternarysearch.ternary_search
    """
    print("== Ternary search ==")
    mountain = [1, 3, 8, 12, 9, 4, 2]
    print(
        f"ternary_search({mountain}) -> {ternary_search(mountain)} "
        f"(peak value {mountain[ternary_search(mountain)]})"
    )
    # Edge cases: the peak at either end, and a single element.
    print(
        f"ternary_search([1, 2, 3, 4]) -> {ternary_search([1, 2, 3, 4])}, "
        f"ternary_search([9, 5, 1]) -> {ternary_search([9, 5, 1])}"
    )
    print(f"ternary_search([7]) -> {ternary_search([7])}")
    try:
        ternary_search([])
    except ValueError as error:
        print(f"ternary_search([]) -> error: {error}")


if __name__ == "__main__":
    main()
