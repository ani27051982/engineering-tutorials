"""All subsets (the power set) by backtracking, in pre-order.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def subsets(items: Sequence[int]) -> list[list[int]]:
    """Return all ``2^n`` subsets of ``items`` in backtracking pre-order.

    ``extend(start)`` first records the current subset, then for every later index
    ``i >= start`` adds ``items[i]``, recurses with ``i + 1`` and removes it again.
    Every node of the recursion tree is a subset, so ``[1, 2, 3]`` gives
    ``[], [1], [1, 2], [1, 2, 3], [1, 3], [2], [2, 3], [3]``.
    Elements keep their input order; equal values are not merged. ``[]`` gives ``[[]]``.

    Complexity: O(n * 2^n) time (2^n subsets, each copied in O(n)), O(n) extra space
    plus the output. Recursion depth is ``n``.
    """
    result: list[list[int]] = []
    current: list[int] = []

    def extend(start: int) -> None:
        result.append(list(current))  # copy: appending `current` itself would alias every entry
        for i in range(start, len(items)):
            current.append(items[i])
            extend(i + 1)
            current.pop()

    extend(0)
    return result


def main() -> None:
    """List every subset in backtracking pre-order, then a non-sequence input.

    Run from ``dsa/python``::

        python3 -m algorithms.backtracking.subsets.subsets
    """
    print("== Subsets ==")
    # Every node of the recursion tree is a subset, recorded on the way down.
    print(f"subsets([1, 2, 3]) -> {subsets([1, 2, 3])}")
    print(f"subsets([]) -> {subsets([])} (just the empty set)")
    print(f"len(subsets(range(10))) -> {len(subsets(list(range(10))))} (2^10)")
    try:
        subsets(None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"subsets(None) -> error: {error}")


if __name__ == "__main__":
    main()
