"""Quick sort with a median-of-three pivot, a three-way partition and O(log n) stack.

Returns a NEW list; the input is never mutated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...).

    Each algorithm file repeats this small protocol on purpose, so that every
    lesson can be read on its own.
    """

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)


def quick_sort(items: Sequence[C]) -> list[C]:
    """Return a new list with ``items`` in ascending order, using quick sort.

    Two classic failure modes are designed out:

    * **Sorted input picks the worst pivot.** A first- or last-element pivot
      makes already sorted input O(n^2) *and* recursion n deep. We use the
      median of the first, middle and last elements instead.
    * **Many equal keys.** A two-way partition keeps all copies of the pivot on
      one side, so ``[4, 4, 4, ...]`` is O(n^2) again. We use a three-way
      ("Dutch national flag") partition: ``< pivot | == pivot | > pivot``.

    We recurse only into the *smaller* side and loop on the larger one, so the
    stack depth is O(log n) even in the worst case.

    Complexity: O(n log n) expected, O(n^2) worst case (very unlikely with
    median-of-three), O(log n) stack. Not stable.
    """
    out = list(items)
    _quick_sort_range(out, 0, len(out) - 1)
    return out


def _quick_sort_range(a: list[C], lo: int, hi: int) -> None:
    """Sort ``a[lo..hi]`` (inclusive) in place."""
    while lo < hi:
        pivot = _median_of_three(a, lo, hi)
        lt, gt = _three_way_partition(a, lo, hi, pivot)
        # Now a[lo:lt] < pivot, a[lt:gt+1] == pivot, a[gt+1:hi+1] > pivot.
        if lt - lo < hi - gt:
            _quick_sort_range(a, lo, lt - 1)  # smaller side: recurse
            lo = gt + 1  # larger side: loop
        else:
            _quick_sort_range(a, gt + 1, hi)
            hi = lt - 1


def _median_of_three(a: list[C], lo: int, hi: int) -> C:
    """Return the median value of ``a[lo]``, ``a[mid]`` and ``a[hi]``."""
    # Written with ``<`` only (no max()) because ``Comparable`` promises nothing else.
    mid = (lo + hi) // 2
    x, y, z = a[lo], a[mid], a[hi]
    if x < y:
        if y < z:
            return y
        return z if x < z else x  # noqa: FURB136
    # here y <= x
    if x < z:
        return x
    return z if y < z else y  # noqa: FURB136


def _three_way_partition(a: list[C], lo: int, hi: int, pivot: C) -> tuple[int, int]:
    """Partition ``a[lo..hi]`` around ``pivot``; return ``(lt, gt)`` bounds of the equal block."""
    lt, i, gt = lo, lo, hi
    while i <= gt:
        if a[i] < pivot:
            a[lt], a[i] = a[i], a[lt]
            lt += 1
            i += 1
        elif pivot < a[i]:
            a[i], a[gt] = a[gt], a[i]
            gt -= 1  # do not advance i: the swapped-in element is unexamined
        else:
            i += 1
    return lt, gt


def main() -> None:
    """Sort with quick sort, including the inputs that break naive versions, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.quicksort.quick_sort
    """
    print("== Quick sort ==")
    numbers = [10, 7, 8, 9, 1, 5]
    print(f"quick_sort({numbers}) -> {quick_sort(numbers)}")
    # Three-way partitioning groups all copies of the pivot at once, so duplicates are cheap.
    print(f"quick_sort([3, 1, 3, 3, 2, 3]) -> {quick_sort([3, 1, 3, 3, 2, 3])}")
    # Median-of-three pivots and recursing into the smaller side keep sorted input safe.
    already = list(range(10_000))
    print(f"quick_sort(10000 sorted numbers) == input -> {quick_sort(already) == already}")
    print(f"quick_sort([]) -> {quick_sort([])}")
    try:
        quick_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"quick_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
