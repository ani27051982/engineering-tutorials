"""Selection sort: repeatedly select the minimum of the unsorted suffix and swap it to the front.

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


def selection_sort(items: Sequence[C]) -> list[C]:
    """Return a new list with ``items`` in ascending order, using selection sort.

    Invariant: before step ``i``, ``out[0:i]`` holds the ``i`` smallest elements
    in their final order. Step ``i`` scans the suffix ``out[i:]`` for its minimum
    (the FIRST one on ties, because only a strictly smaller element replaces the
    current candidate) and swaps it into position ``i``.

    That long-distance swap can jump an element over an equal one
    (``[2a, 2b, 1]`` becomes ``[1, 2b, 2a]``), so selection sort is NOT stable.
    Its one virtue: at most ``n - 1`` swaps, useful when writes are expensive.

    Complexity: O(n^2) comparisons in every case (it never notices sorted input);
    O(1) extra space besides the output copy. Not stable.
    """
    out = list(items)
    for i in range(len(out)):
        smallest = i
        for j in range(i + 1, len(out)):
            if out[j] < out[smallest]:
                smallest = j
        out[i], out[smallest] = out[smallest], out[i]
    return out


def main() -> None:
    """Sort a small list with selection sort, show the edge cases, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.selectionsort.selection_sort
    """
    print("== Selection sort ==")
    numbers = [5, 2, 9, 1, 5, 6]
    # Each pass selects the minimum of the unsorted suffix and swaps it into place:
    # always n(n-1)/2 comparisons, but at most n - 1 swaps.
    print(f"selection_sort({numbers}) -> {selection_sort(numbers)}")
    print(f"selection_sort(['pear', 'apple', 'fig']) -> {selection_sort(['pear', 'apple', 'fig'])}")
    print(f"selection_sort([]) -> {selection_sort([])}, selection_sort([7]) -> {selection_sort([7])}")
    try:
        selection_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"selection_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
