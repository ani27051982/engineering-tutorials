"""Counting sort for integer keys: count each key, turn counts into positions, place elements.

Returns a NEW list; the input is never mutated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any, TypeVar, overload

T = TypeVar("T")


@overload
def counting_sort(items: Sequence[int]) -> list[int]: ...
@overload
def counting_sort(items: Sequence[T], *, key: Callable[[T], int]) -> list[T]: ...


def counting_sort(items: Sequence[Any], *, key: Callable[[Any], int] | None = None) -> list[Any]:
    """Return a new list sorted by integer key (the items themselves by default).

    No two elements are ever compared, so the O(n log n) lower bound for
    comparison sorts does not apply. Steps:

    1. ``low = min``, ``high = max``; ``counts`` has one slot per possible key,
       key ``k`` lives at ``counts[k - low]`` (the offset handles negatives).
    2. Count every key.
    3. Prefix sums: ``counts[i]`` becomes one past the LAST output slot of key ``low + i``.
    4. Walk the input from RIGHT to LEFT: decrement the key's slot and put the
       element there. The last equal key fills the last slot, so equal keys keep
       their input order. Walking left to right with these end positions would
       reverse them: that is the classic stability bug.

    Because whole elements are placed (not just re-emitted keys), ``key`` lets
    the same code sort records by an integer field, stably. This is exactly the
    per-digit step of radix sort.

    Complexity: O(n + k) time and O(n + k) extra space, where ``k = max - min + 1``.
    Great for small ranges (ages, grades), terrible for ``[0, 10**9]``. Stable.
    """
    sort_key: Callable[[Any], int] = key if key is not None else _identity
    values = list(items)
    if not values:
        return values
    low = min(sort_key(x) for x in values)
    high = max(sort_key(x) for x in values)
    counts = [0] * (high - low + 1)
    for x in values:
        counts[sort_key(x) - low] += 1
    for i in range(1, len(counts)):
        counts[i] += counts[i - 1]  # now: one past the last slot for key low + i
    out: list[Any] = [None] * len(values)
    for x in reversed(values):  # right to left: this is what makes it stable
        slot = sort_key(x) - low
        counts[slot] -= 1
        out[counts[slot]] = x
    return out


def _identity(value: int) -> int:
    """Return ``value`` unchanged (the default sort key)."""
    return value


def main() -> None:
    """Sort integers by counting, including negatives and records by key, then a non-integer key.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.countingsort.counting_sort
    """
    print("== Counting sort ==")
    numbers = [4, 2, 2, 8, 3, 3, 1]
    print(f"counting_sort({numbers}) -> {counting_sort(numbers)}")
    # Keys are offset by the minimum, so negative numbers need no special case.
    print(f"counting_sort([3, -1, 0, -5, 2]) -> {counting_sort([3, -1, 0, -5, 2])}")
    # The right-to-left placement keeps equal keys in input order: stable.
    grades = [("ann", 2), ("bob", 1), ("cy", 2), ("di", 1)]
    print(f"counting_sort(grades, key=grade) -> {counting_sort(grades, key=lambda g: g[1])}")
    print(f"counting_sort([]) -> {counting_sort([])}")
    try:
        counting_sort([1.5, 2])  # type: ignore[list-item]
    except TypeError as error:
        print(f"counting_sort([1.5, 2]) -> error: {error} (keys must be integers)")


if __name__ == "__main__":
    main()
