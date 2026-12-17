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


def main() -> None:
    """Find two values with a given sum by closing in from both ends, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.twopointers.pairsum.pair_sum
    """
    print("== Pair sum (two pointers) ==")
    items = [1, 2, 4, 7, 11, 15]
    # Too small -> move the left pointer right; too big -> move the right pointer left.
    print(f"pair_sum({items}, 15) -> {pair_sum(items, 15)} (4 + 11)")
    print(f"pair_sum({items}, 100) -> {pair_sum(items, 100)} (no pair)")
    print(f"pair_sum([5], 10) -> {pair_sum([5], 10)} (one element cannot pair with itself)")
    try:
        pair_sum([1, 2, 3], None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"pair_sum([1, 2, 3], None) -> error: {error}")


if __name__ == "__main__":
    main()
