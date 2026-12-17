"""Merge sort: split into halves, sort each, merge.

Written bottom-up (merge runs of width 1, 2, 4, ...) so there is no recursion
at all, and therefore no recursion-depth limit. Returns a NEW list.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any, Protocol, TypeVar, overload


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...).

    Each algorithm file repeats this small protocol on purpose, so that every
    lesson can be read on its own.
    """

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)
T = TypeVar("T")


@overload
def merge_sort(items: Sequence[C]) -> list[C]: ...
@overload
def merge_sort(items: Sequence[T], *, key: Callable[[T], Comparable]) -> list[T]: ...


def merge_sort(items: Sequence[Any], *, key: Callable[[Any], Any] | None = None) -> list[Any]:
    """Return a new list with ``items`` in ascending order (of ``key(item)`` if given), using merge sort.

    Invariant: at the start of each pass, ``src`` consists of sorted runs of
    length ``width`` (the last run may be shorter). One pass merges neighbouring
    runs, doubling ``width``. The top-down textbook version (split at ``n // 2``,
    recurse, merge) produces exactly the same output, because any stable merge
    order does; bottom-up simply avoids Python's recursion limit.

    ``key`` works like the ``key`` of :func:`sorted`: only ``key(item)`` is compared.

    Complexity: O(n log n) time in every case, O(n) extra space. Stable.
    """
    sort_key: Callable[[Any], Any] = key if key is not None else _identity
    src = list(items)
    n = len(src)
    width = 1
    while width < n:
        dst: list[Any] = []
        for lo in range(0, n, 2 * width):
            mid = min(lo + width, n)
            hi = min(lo + 2 * width, n)
            dst.extend(_merge(src, lo, mid, hi, sort_key))
        src = dst
        width *= 2
    return src


def _merge(a: list[Any], lo: int, mid: int, hi: int, key: Callable[[Any], Any]) -> list[Any]:
    """Merge the sorted runs ``a[lo:mid]`` and ``a[mid:hi]`` into a new list."""
    out: list[Any] = []
    i, j = lo, mid
    while i < mid and j < hi:
        # Take from the right only if strictly smaller: ties go left (stability).
        if key(a[j]) < key(a[i]):
            out.append(a[j])
            j += 1
        else:
            out.append(a[i])
            i += 1
    out.extend(a[i:mid])
    out.extend(a[j:hi])
    return out


def _identity(value: Any) -> Any:
    """Return ``value`` unchanged (the default sort key)."""
    return value


def main() -> None:
    """Sort a small list with merge sort, show stability with a key, a deep input and a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.mergesort.merge_sort
    """
    print("== Merge sort ==")
    numbers = [38, 27, 43, 3, 9, 82, 10]
    print(f"merge_sort({numbers}) -> {merge_sort(numbers)}")
    # The merge takes from the LEFT half on ties, which is what makes merge sort stable.
    people = [("ann", 30), ("bob", 25), ("cy", 30), ("di", 25)]
    print(f"merge_sort(people, key=age) -> {merge_sort(people, key=lambda p: p[1])}")
    # Bottom-up (no recursion), so a long input cannot hit Python's recursion limit.
    big = list(range(5000, 0, -1))
    print(f"merge_sort(5000 descending numbers)[:5] -> {merge_sort(big)[:5]}")
    print(f"merge_sort([]) -> {merge_sort([])}")
    try:
        merge_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"merge_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
