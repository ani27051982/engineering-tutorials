"""Heap sort: build a binary max-heap inside the list, then move the max to the end.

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


def heap_sort(items: Sequence[C]) -> list[C]:
    """Return a new list with ``items`` in ascending order, using heap sort.

    Phase 1 turns the list into a max-heap (children of ``i`` are ``2i+1`` and
    ``2i+2``, each parent >= its children). Phase 2 repeatedly swaps the max to
    the end and restores the heap on the shrinking prefix.

    Complexity: O(n log n) time in every case, O(1) extra space beyond the copy.
    Not stable.
    """
    out = list(items)
    n = len(out)
    # Leaves (indexes >= n // 2) are already heaps; fix parents bottom-up.
    for start in range(n // 2 - 1, -1, -1):
        _sift_down(out, start, n)
    for end in range(n - 1, 0, -1):
        out[0], out[end] = out[end], out[0]  # max goes to its final place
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


def main() -> None:
    """Sort a small list with heap sort, show the edge cases, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.heapsort.heap_sort
    """
    print("== Heap sort ==")
    numbers = [12, 11, 13, 5, 6, 7]
    # Build a max-heap in place, then repeatedly swap the maximum to the end and sift down.
    print(f"heap_sort({numbers}) -> {heap_sort(numbers)}")
    print(f"heap_sort([2, 2, 1, 1]) -> {heap_sort([2, 2, 1, 1])}")
    print(f"heap_sort([]) -> {heap_sort([])}, heap_sort([4]) -> {heap_sort([4])}")
    try:
        heap_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"heap_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
