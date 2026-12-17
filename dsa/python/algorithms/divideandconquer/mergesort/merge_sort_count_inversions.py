"""Merge sort that also counts inversions: the divide-and-conquer pattern in its purest form.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import TypedDict


class InversionCount(TypedDict):
    """Result of :func:`merge_sort_count_inversions`. A plain dict at run time, like the fixture."""

    sorted: list[int]
    inversions: int


def _sort_and_count(items: list[int]) -> tuple[list[int], int]:
    """Return ``items`` sorted and its inversion count. Recursion depth is O(log n)."""
    if len(items) <= 1:
        return list(items), 0
    mid = len(items) // 2
    left, left_inversions = _sort_and_count(items[:mid])  # divide
    right, right_inversions = _sort_and_count(items[mid:])
    merged: list[int] = []
    inversions = left_inversions + right_inversions  # pairs inside each half
    i = j = 0
    while i < len(left) and j < len(right):  # combine: pairs that cross the halves
        if left[i] <= right[j]:  # <=: on a tie take LEFT, so equal values are not counted
            merged.append(left[i])
            i += 1
        else:
            merged.append(right[j])
            # right[j] jumps ahead of every left value not yet merged, and they are all
            # larger than it (left is sorted): that is len(left) - i inversions at once.
            inversions += len(left) - i
            j += 1
    merged.extend(left[i:])
    merged.extend(right[j:])
    return merged, inversions


def merge_sort_count_inversions(items: Sequence[int]) -> InversionCount:
    """Return ``{"sorted": ..., "inversions": ...}`` for ``items`` (the input is not changed).

    An inversion is a pair ``i < j`` with ``items[i] > items[j]``; equal values are not
    an inversion. It measures how far a list is from sorted: 0 for sorted input,
    ``n(n-1)/2`` for strictly decreasing input.

    Divide and conquer: split in half, sort and count each half recursively, then count
    the pairs that cross the split *while merging*. When the merge takes ``right[j]``,
    every remaining left value is greater than it, so ``len(left) - i`` crossing
    inversions are counted in one step instead of one at a time.

    Complexity: O(n log n) time (T(n) = 2T(n/2) + O(n)), O(n) extra space,
    O(log n) recursion depth.
    """
    ordered, inversions = _sort_and_count(list(items))
    return {"sorted": ordered, "inversions": inversions}


def main() -> None:
    """Count out-of-order pairs while merge sorting, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.divideandconquer.mergesort.merge_sort_count_inversions
    """
    print("== Merge sort counting inversions ==")
    # When the merge takes from the right half, it jumps over every element left in the
    # left half: each of those is one inversion, counted in O(1) instead of pair by pair.
    print(f"merge_sort_count_inversions([2, 4, 1, 3, 5]) -> {merge_sort_count_inversions([2, 4, 1, 3, 5])}")
    print(
        f"merge_sort_count_inversions([5, 4, 3, 2, 1]) -> {merge_sort_count_inversions([5, 4, 3, 2, 1])} "
        "(n(n-1)/2, the maximum)"
    )
    # Equal values are not inversions.
    print(f"merge_sort_count_inversions([1, 1, 1]) -> {merge_sort_count_inversions([1, 1, 1])}")
    try:
        merge_sort_count_inversions([2, "1"])  # type: ignore[list-item]
    except TypeError as error:
        print(f"merge_sort_count_inversions([2, '1']) -> error: {error}")


if __name__ == "__main__":
    main()
