"""Quickselect: the k-th smallest value by partitioning and keeping only one side.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def quickselect(items: Sequence[int], k: int) -> int:
    """Return the ``k``-th smallest value of ``items``; ``k`` is **1-based** (1 = minimum, n = maximum).

    Duplicates count separately, so the result equals ``sorted(items)[k - 1]``.
    Works on a copy; the input is not changed.

    Like quick sort, partition around a pivot; unlike quick sort, continue in only the
    one side that contains position ``k - 1``. Pivot rule: the last element of the
    current range, Lomuto partition (values ``< pivot`` move to the front, then the pivot
    is swapped into its final sorted position ``store``). Then:

    * ``store == k - 1``: the pivot is the answer;
    * ``store < k - 1``: the answer is to the right, continue with ``store + 1 .. hi``;
    * otherwise continue with ``lo .. store - 1``.

    The loop replaces recursion, so there is no depth limit to hit.

    Raises:
        ValueError: if ``k < 1`` or ``k > len(items)`` (so an empty list always raises).

    Complexity: O(n) average (n + n/2 + n/4 + ...), O(n^2) worst case (e.g. sorted input
    with a last-element pivot). A random pivot makes the worst case unlikely; median of
    medians guarantees O(n). O(n) space for the copy.
    """
    if not 1 <= k <= len(items):
        raise ValueError(f"k must be between 1 and {len(items)}, got {k}")
    values = list(items)
    lo, hi, target = 0, len(values) - 1, k - 1
    while True:
        pivot, store = values[hi], lo
        for i in range(lo, hi):
            if values[i] < pivot:
                values[i], values[store] = values[store], values[i]
                store += 1
        values[store], values[hi] = values[hi], values[store]
        # Invariant: values[lo:store] < pivot == values[store] <= values[store+1:hi+1].
        # Each pass removes at least the pivot from the range, so equal keys cannot loop forever.
        if store == target:
            return values[store]
        if store < target:
            lo = store + 1
        else:
            hi = store - 1
