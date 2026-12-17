"""All subsets by counting through bitmasks.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence

#: Largest input accepted: 2^20 (about a million) subsets is already a lot of lists.
MAX_ITEMS = 20


def bitmask_subsets(items: Sequence[int]) -> list[list[int]]:
    """Return all ``2^n`` subsets of ``items``, one per bitmask ``0 .. 2^n - 1`` in ascending order.

    Bit ``i`` of ``mask`` says whether ``items[i]`` is in the subset; elements are listed
    in index order. Counting from 0 to ``2^n - 1`` visits every combination of bits exactly
    once, with no recursion: ``[1, 2, 3]`` gives
    ``[], [1], [2], [1, 2], [3], [1, 3], [2, 3], [1, 2, 3]``. Duplicates are not merged.

    Raises:
        ValueError: with more than ``MAX_ITEMS`` (20) items, checked before generating anything.

    Complexity: O(n * 2^n) time, O(n * 2^n) output.
    """
    n = len(items)
    if n > MAX_ITEMS:
        raise ValueError(f"at most {MAX_ITEMS} items, got {n}")
    return [[items[i] for i in range(n) if mask >> i & 1] for mask in range(1 << n)]


def main() -> None:
    """List subsets by counting in binary (bit i set = take item i), then too many items.

    Run from ``dsa/python``::

        python3 -m algorithms.bitmanipulation.bitmasksubsets.bitmask_subsets
    """
    print("== Subsets via bitmasks ==")
    items = [1, 2, 3]
    for mask, subset in enumerate(bitmask_subsets(items)):
        print(f"  mask {mask:03b} -> {subset}")
    print(f"bitmask_subsets([]) -> {bitmask_subsets([])}")
    # 2^n grows fast, so the lesson caps n to keep the output manageable.
    try:
        bitmask_subsets(list(range(MAX_ITEMS + 1)))
    except ValueError as error:
        print(f"bitmask_subsets({MAX_ITEMS + 1} items) -> error: {error}")


if __name__ == "__main__":
    main()
