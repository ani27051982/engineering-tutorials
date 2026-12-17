"""Bucket sort for integer keys: ``n`` equal-width buckets over ``[min, max]``, insertion sort inside.

Returns a NEW list; the input is never mutated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any, TypeVar, overload

T = TypeVar("T")


@overload
def bucket_sort(items: Sequence[int]) -> list[int]: ...
@overload
def bucket_sort(items: Sequence[T], *, key: Callable[[T], int]) -> list[T]: ...


def bucket_sort(items: Sequence[Any], *, key: Callable[[Any], int] | None = None) -> list[Any]:
    """Return a new list sorted by integer key, using ``n = len(items)`` buckets.

    Steps:

    1. ``low = min``, ``width = max - min + 1`` (the number of possible keys).
    2. Element ``x`` goes to bucket ``(key(x) - low) * n // width``. Because
       ``key(x) - low <= width - 1``, the index is always in ``[0, n - 1]``.
       Dividing by ``max - min`` instead (a common slip) sends the maximum to
       bucket ``n``, which does not exist. In fixed-width languages the product
       needs 64 bits; Python ints never overflow.
    3. Elements are appended in input order, each bucket is insertion-sorted
       (stable, and fast because a bucket is small on uniform data), and the
       buckets are concatenated in order.

    Invariant: every key in bucket ``b`` is smaller than every key in bucket
    ``b + 1`` (the mapping is monotone), so concatenation yields a sorted list.
    Both distribution and insertion sort preserve the order of equal keys, so
    the result is stable.

    Complexity: O(n) expected time for uniformly spread keys, O(n^2) worst (all
    keys in one bucket); O(n) extra space. Stable.
    """
    sort_key: Callable[[Any], int] = key if key is not None else _identity
    values = list(items)
    n = len(values)
    if n == 0:
        return values
    low = min(sort_key(x) for x in values)
    width = max(sort_key(x) for x in values) - low + 1
    buckets: list[list[Any]] = [[] for _ in range(n)]
    for x in values:
        buckets[(sort_key(x) - low) * n // width].append(x)
    out: list[Any] = []
    for bucket in buckets:
        _insertion_sort_in_place(bucket, sort_key)
        out.extend(bucket)
    return out


def _insertion_sort_in_place(bucket: list[Any], sort_key: Callable[[Any], int]) -> None:
    """Stable insertion sort of one (usually tiny) bucket, in place."""
    for i in range(1, len(bucket)):
        current = bucket[i]
        j = i - 1
        while j >= 0 and sort_key(current) < sort_key(bucket[j]):  # strict: stable
            bucket[j + 1] = bucket[j]
            j -= 1
        bucket[j + 1] = current


def _identity(value: int) -> int:
    """Return ``value`` unchanged (the default sort key)."""
    return value
