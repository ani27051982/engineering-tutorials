"""Insertion sort: grow a sorted prefix one element at a time.

Returns a NEW list; the input is never mutated.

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
def insertion_sort(items: Sequence[C]) -> list[C]: ...
@overload
def insertion_sort(items: Sequence[T], *, key: Callable[[T], Comparable]) -> list[T]: ...


def insertion_sort(items: Sequence[Any], *, key: Callable[[Any], Any] | None = None) -> list[Any]:
    """Return a new list with items in ascending order (of ``key(item)`` if given), using insertion sort.

    Invariant: before step ``i``, ``out[0:i]`` is sorted. Each step slides
    ``out[i]`` left past elements whose key is strictly larger.

    ``key`` works like the ``key`` of :func:`sorted`: only ``key(item)`` is
    compared, so records such as ``[3, "tag"]`` can be sorted by one field.

    Complexity: O(n^2) time worst/average, O(n) on already sorted input;
    O(n) extra space for the copy. Stable.
    """
    sort_key: Callable[[Any], Any] = key if key is not None else _identity
    out = list(items)
    for i in range(1, len(out)):
        current = out[i]
        j = i - 1
        # Strict ``<`` keeps equal elements in their original order (stability).
        while j >= 0 and sort_key(current) < sort_key(out[j]):
            out[j + 1] = out[j]
            j -= 1
        out[j + 1] = current
    return out


def _identity(value: Any) -> Any:
    """Return ``value`` unchanged (the default sort key)."""
    return value
