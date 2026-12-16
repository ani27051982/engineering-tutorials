"""Counting sort for integers: count each value, then write the values back in order.

Returns a NEW list; the input is never mutated.
"""

from __future__ import annotations

from collections.abc import Sequence


def counting_sort(items: Sequence[int]) -> list[int]:
    """Return a new list with the integers in ``items`` in ascending order.

    No comparisons between elements, so the O(n log n) lower bound for
    comparison sorts does not apply. Handles negatives by offsetting by the
    minimum value.

    Complexity: O(n + k) time and O(k) extra space, where ``k = max - min + 1``.
    Great for small ranges (ages, grades), terrible for ``[0, 10**9]``.
    """
    if not items:
        return []
    low, high = min(items), max(items)
    counts = [0] * (high - low + 1)
    for x in items:
        counts[x - low] += 1
    out: list[int] = []
    for offset, count in enumerate(counts):
        out.extend([offset + low] * count)
    return out
