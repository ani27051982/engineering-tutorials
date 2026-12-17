"""Binary search on a sorted sequence: leftmost match, lower bound, rotated array.

All searches here except ``search_rotated`` use the *half-open* interval
``[lo, hi)``: ``lo`` is the first candidate, ``hi`` is one past the last. The
loop runs while the interval is non-empty (``lo < hi``). Sticking to one
convention is the easiest way to avoid off-by-one errors and infinite loops.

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


def lower_bound(items: Sequence[C], target: C) -> int:
    """Return the first index ``i`` with ``items[i] >= target`` (``len(items)`` if none).

    This is also the position where ``target`` would be inserted to keep the
    list sorted (like :func:`bisect.bisect_left`). Requires sorted input.

    Invariant: everything left of ``lo`` is ``< target``; everything at or right
    of ``hi`` is ``>= target``. Complexity: O(log n) time, O(1) space.
    """
    lo, hi = 0, len(items)
    while lo < hi:
        # Python ints never overflow, but in Java/C++ write lo + (hi - lo) // 2.
        mid = (lo + hi) // 2
        if items[mid] < target:
            lo = mid + 1
        else:
            hi = mid
    return lo


def binary_search(items: Sequence[C], target: C) -> int:
    """Return the LEFTMOST index of ``target`` in sorted ``items``, or -1.

    Built on :func:`lower_bound` so that, with duplicates, the first copy is
    returned rather than whichever one a mid-point happens to hit.
    Complexity: O(log n) time, O(1) space.
    """
    i = lower_bound(items, target)
    # target == items[i] written with < only, so any Comparable works.
    if i < len(items) and not (target < items[i]):
        return i
    return -1


def search_rotated(items: Sequence[C], target: C) -> int:
    """Find ``target`` in a sorted list of DISTINCT values that was rotated, e.g. ``[4,5,6,0,1,2]``.

    At every step at least one half of ``[lo, hi]`` is sorted. We check whether
    ``target`` lies in that sorted half and discard the other half otherwise.
    Returns the index or -1. Complexity: O(log n) time, O(1) space.
    """
    lo, hi = 0, len(items) - 1  # closed interval here: the comparisons read more naturally
    while lo <= hi:
        mid = (lo + hi) // 2
        if not (items[mid] < target) and not (target < items[mid]):
            return mid
        if not (items[mid] < items[lo]):  # left half [lo, mid] is sorted
            if not (target < items[lo]) and target < items[mid]:
                hi = mid - 1
            else:
                lo = mid + 1
        else:  # right half [mid, hi] is sorted
            if items[mid] < target and not (items[hi] < target):
                lo = mid + 1
            else:
                hi = mid - 1
    return -1


def main() -> None:
    """Show leftmost binary search, lower bound and the rotated-array variant, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.searching.binarysearch.binary_search
    """
    print("== Binary search ==")
    items = [1, 3, 3, 3, 5, 8, 13]
    print(f"binary_search({items}, 8) -> {binary_search(items, 8)}")
    # Leftmost: among the three 3s the first index wins, not whichever the halving hits first.
    print(f"binary_search({items}, 3) -> {binary_search(items, 3)}")
    print(f"binary_search({items}, 4) -> {binary_search(items, 4)} (not found)")
    # lower_bound is the insertion point: where 4 would go to keep the list sorted.
    print(
        f"lower_bound({items}, 4) -> {lower_bound(items, 4)}, "
        f"lower_bound({items}, 99) -> {lower_bound(items, 99)}"
    )
    rotated = [4, 5, 6, 0, 1, 2]
    print(
        f"search_rotated({rotated}, 1) -> {search_rotated(rotated, 1)}, "
        f"search_rotated({rotated}, 3) -> {search_rotated(rotated, 3)}"
    )
    print(f"binary_search([], 1) -> {binary_search([], 1)}")
    try:
        binary_search([1, 2, 3], "2")
    except TypeError as error:
        print(f"binary_search([1, 2, 3], '2') -> error: {error}")


if __name__ == "__main__":
    main()
