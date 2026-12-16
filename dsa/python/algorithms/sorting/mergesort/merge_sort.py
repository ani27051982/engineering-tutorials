"""Merge sort: split into halves, sort each, merge.

Written bottom-up (merge runs of width 1, 2, 4, ...) so there is no recursion
at all, and therefore no recursion-depth limit. Returns a NEW list.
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


def merge_sort(items: Sequence[C]) -> list[C]:
    """Return a new list with ``items`` in ascending order, using bottom-up merge sort.

    Invariant: at the start of each pass, ``src`` consists of sorted runs of
    length ``width`` (the last run may be shorter). One pass merges neighbouring
    runs, doubling ``width``.

    Complexity: O(n log n) time in every case, O(n) extra space. Stable.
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
    """Merge the sorted runs ``a[lo:mid]`` and ``a[mid:hi]`` into a new list."""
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
