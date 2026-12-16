"""Five sorting algorithms that all return a NEW sorted list.

None of these functions mutate their input: each one copies it first and sorts
the copy. That makes them safe to call on data the caller still needs, and it
makes tests simple (compare the result with ``sorted(xs)`` and check ``xs`` is
unchanged).

The comparison sorts work on anything that supports ``<``. ``counting_sort``
works on integers only, which is exactly why it can beat O(n log n).
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...)."""

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)


def insertion_sort(items: Sequence[C]) -> list[C]:
    """Sort by growing a sorted prefix one element at a time.

    Invariant: before step ``i``, ``out[0:i]`` is sorted. Each step slides
    ``out[i]`` left past larger elements.

    Complexity: O(n^2) time worst/average, O(n) on already sorted input;
    O(n) extra space for the copy. Stable.
    """
    out = list(items)
    for i in range(1, len(out)):
        current = out[i]
        j = i - 1
        # Strict ``<`` keeps equal elements in their original order (stability).
        while j >= 0 and current < out[j]:
            out[j + 1] = out[j]
            j -= 1
        out[j + 1] = current
    return out


def merge_sort(items: Sequence[C]) -> list[C]:
    """Sort by splitting in halves, sorting each, and merging.

    Written bottom-up (merge runs of width 1, 2, 4, ...) so recursion depth is
    never an issue. Complexity: O(n log n) time in every case, O(n) extra space.
    Stable.
    """
    src = list(items)
    n = len(src)
    width = 1
    while width < n:
        dst: list[C] = []
        for lo in range(0, n, 2 * width):
            mid = min(lo + width, n)
            hi = min(lo + 2 * width, n)
            dst.extend(_merge(src, lo, mid, hi))
        src = dst
        width *= 2
    return src


def _merge(a: list[C], lo: int, mid: int, hi: int) -> list[C]:
    """Merge the sorted runs ``a[lo:mid]`` and ``a[mid:hi]``."""
    out: list[C] = []
    i, j = lo, mid
    while i < mid and j < hi:
        # Take from the right only if strictly smaller: ties go left (stability).
        if a[j] < a[i]:
            out.append(a[j])
            j += 1
        else:
            out.append(a[i])
            i += 1
    out.extend(a[i:mid])
    out.extend(a[j:hi])
    return out


def quick_sort(items: Sequence[C]) -> list[C]:
    """Sort by partitioning around a pivot.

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


def heap_sort(items: Sequence[C]) -> list[C]:
    """Sort with a binary max-heap built inside the list itself.

    Phase 1 turns the list into a max-heap (children of ``i`` are ``2i+1`` and
    ``2i+2``, each parent >= its children). Phase 2 repeatedly swaps the max to
    the end and restores the heap on the shrinking prefix.

    Complexity: O(n log n) time in every case, O(1) extra space beyond the copy.
    Not stable.
    """
    out = list(items)
    n = len(out)
    for start in range(n // 2 - 1, -1, -1):
        _sift_down(out, start, n)
    for end in range(n - 1, 0, -1):
        out[0], out[end] = out[end], out[0]
        _sift_down(out, 0, end)
    return out


def _sift_down(a: list[C], root: int, size: int) -> None:
    """Move ``a[root]`` down until both children are not larger (heap of length ``size``)."""
    while True:
        largest = root
        left, right = 2 * root + 1, 2 * root + 2
        if left < size and a[largest] < a[left]:
            largest = left
        if right < size and a[largest] < a[right]:
            largest = right
        if largest == root:
            return
        a[root], a[largest] = a[largest], a[root]
        root = largest


def counting_sort(items: Sequence[int]) -> list[int]:
    """Sort integers by counting how many times each value occurs.

    No comparisons between elements, so the O(n log n) lower bound for
    comparison sorts does not apply. Handles negatives by offsetting by the
    minimum value.

    Complexity: O(n + k) time and O(k) extra space, where ``k = max - min + 1``.
    Great for small ranges (ages, grades), terrible for ``[0, 10**9]``.
    """
    if not items:
        return []
    low, high = min(items), max(items)
    counts = [0] * (high - low + 1)
    for x in items:
        counts[x - low] += 1
    out: list[int] = []
    for offset, count in enumerate(counts):
        out.extend([offset + low] * count)
    return out
