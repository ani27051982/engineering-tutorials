"""LSD radix sort, base 10, for integer keys (negatives included).

Returns a NEW list; the input is never mutated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any, TypeVar, overload

T = TypeVar("T")

#: Digits are taken in base 10 so that each pass is easy to follow by hand.
BASE = 10


@overload
def radix_sort(items: Sequence[int]) -> list[int]: ...
@overload
def radix_sort(items: Sequence[T], *, key: Callable[[T], int]) -> list[T]: ...


def radix_sort(items: Sequence[Any], *, key: Callable[[Any], int] | None = None) -> list[Any]:
    """Return a new list sorted by integer key, least significant digit first.

    Steps:

    1. **Shift** every key by the minimum: ``shifted = key - low >= 0``. Digit
       extraction on negative numbers is a classic trap (``-45 % 10`` is 5 in
       Python but -5 in Java/C), and shifting avoids it with one uniform loop.
       We move whole elements, never rewritten keys, so nothing needs un-shifting.
    2. For ``place = 1, 10, 100, ...``: distribute the elements into 10 buckets by
       the digit ``shifted // place % 10``, in their current order, and
       concatenate the buckets. Each pass is a **stable** distribution.
    3. Stop once ``place`` exceeds ``max - min`` (every digit of the largest
       shifted key has been used); at least one pass always runs.

    Invariant: after the pass for ``place``, the elements are sorted by the last
    ``log10(place) + 1`` digits of their shifted key. This only holds because
    each pass is stable: ties on the current digit keep the order of the
    previous passes. Hence the result is STABLE too, and ``key`` lets you sort
    records by an integer field.

    Complexity: O(d * (n + 10)) time, ``d`` = number of decimal digits of
    ``max - min``; O(n) extra space for the buckets. Stable.
    """
    sort_key: Callable[[Any], int] = key if key is not None else _identity
    out = list(items)
    if not out:
        return out
    low = min(sort_key(x) for x in out)
    span = max(sort_key(x) for x in out) - low  # largest shifted key (up to 2e9: fine in 64 bits)
    place = 1
    while True:
        buckets: list[list[Any]] = [[] for _ in range(BASE)]
        for x in out:  # input order -> stable distribution
            buckets[(sort_key(x) - low) // place % BASE].append(x)
        out = [x for bucket in buckets for x in bucket]
        place *= BASE
        if place > span:
            break
    return out


def _identity(value: int) -> int:
    """Return ``value`` unchanged (the default sort key)."""
    return value


def main() -> None:
    """Sort integers digit by digit, including negatives and records by key, then a non-integer key.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.radixsort.radix_sort
    """
    print("== Radix sort (LSD, base 10) ==")
    numbers = [170, 45, 75, 90, 802, 24, 2, 66]
    # Three passes (ones, tens, hundreds); each pass is a stable bucket distribution.
    print(f"radix_sort({numbers}) -> {radix_sort(numbers)}")
    # Keys are shifted by the minimum first, which sidesteps digit tricks on negatives.
    print(f"radix_sort([-45, 12, -3, 0, 7]) -> {radix_sort([-45, 12, -3, 0, 7])}")
    orders = [("x", 102), ("y", 7), ("z", 102), ("w", 7)]
    print(f"radix_sort(orders, key=amount) -> {radix_sort(orders, key=lambda o: o[1])}")
    print(f"radix_sort([]) -> {radix_sort([])}")
    try:
        radix_sort([1.5, 2])  # type: ignore[list-item]
    except TypeError as error:
        print(f"radix_sort([1.5, 2]) -> error: {error} (keys must be integers)")


if __name__ == "__main__":
    main()
