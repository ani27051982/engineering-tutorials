"""Pair sum in a sorted array with two pointers moving towards each other.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def pair_sum(sorted_items: Sequence[int], target: int) -> list[int]:
    """Return ``[i, j]`` (``i < j``) with ``sorted_items[i] + sorted_items[j] == target``, or ``[]``.

    Why it works: if the sum is too small, ``sorted_items[i]`` paired with the
    largest value still in play is too small, so it is too small with every
    other partner too; ``i`` can be dropped (move it right). Symmetrically, a
    sum that is too big drops ``j`` (move it left). This is exactly the loop of
    the shared reference, so every language returns the same pair.

    Requires ascending input. Complexity: O(n) time, O(1) space.
    """
    i, j = 0, len(sorted_items) - 1
    while i < j:
        total = sorted_items[i] + sorted_items[j]
        if total == target:
            return [i, j]
        if total < target:
            i += 1
        else:
            j -= 1
    return []
