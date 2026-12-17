"""Bubble sort: swap adjacent out-of-order neighbours until a pass makes no swap.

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
def bubble_sort(items: Sequence[C]) -> list[C]: ...
@overload
def bubble_sort(items: Sequence[T], *, key: Callable[[T], Comparable]) -> list[T]: ...


def bubble_sort(items: Sequence[Any], *, key: Callable[[Any], Any] | None = None) -> list[Any]:
    """Return a new list with ``items`` in ascending order (of ``key(item)`` if given), using bubble sort.

    Each pass walks ``a[0..end]`` and swaps a pair when ``key(a[i + 1]) < key(a[i])``.
    Invariant: after the pass that ends at ``end``, ``a[end:]`` holds the largest
    elements in their final places (the biggest one "bubbles" to the end), so the
    next pass can stop one position earlier. A pass without a single swap proves
    the list is sorted, so we stop early: one pass, O(n), on sorted input.

    The comparison is strict, so equal keys are never swapped: the sort is
    STABLE, which is why ``key`` is offered (sort records by one field).

    Complexity: O(n^2) time worst/average, O(n) best (already sorted);
    O(1) extra space besides the output copy. Stable.
    """
    sort_key: Callable[[Any], Any] = key if key is not None else _identity
    out = list(items)
    for end in range(len(out) - 1, 0, -1):
        swapped = False
        for i in range(end):
            if sort_key(out[i + 1]) < sort_key(out[i]):  # strict <: equal keys stay put
                out[i], out[i + 1] = out[i + 1], out[i]
                swapped = True
        if not swapped:
            break  # no swap in a whole pass: already sorted
    return out


def _identity(value: Any) -> Any:
    """Return ``value`` unchanged (the default sort key)."""
    return value


def main() -> None:
    """Sort a small list with bubble sort, show it is stable, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.bubblesort.bubble_sort
    """
    print("== Bubble sort ==")
    numbers = [5, 2, 9, 1, 5, 6]
    print(f"bubble_sort({numbers}) -> {bubble_sort(numbers)} (input unchanged: {numbers})")
    # Swapping only on a strict ">" never moves equal keys past each other: stable.
    people = [("ann", 30), ("bob", 25), ("cy", 30), ("di", 25)]
    print(f"bubble_sort(people, key=age) -> {bubble_sort(people, key=lambda p: p[1])}")
    # A pass with no swaps proves the list is sorted, so sorted input costs one O(n) pass.
    print(f"bubble_sort([1, 2, 3]) -> {bubble_sort([1, 2, 3])}, bubble_sort([]) -> {bubble_sort([])}")
    try:
        bubble_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"bubble_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
