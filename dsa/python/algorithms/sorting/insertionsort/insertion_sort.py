"""Insertion sort: grow a sorted prefix one element at a time.

Returns a NEW list; the input is never mutated.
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


def insertion_sort(items: Sequence[C]) -> list[C]:
    """Return a new list with items in ascending order, using insertion sort.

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
