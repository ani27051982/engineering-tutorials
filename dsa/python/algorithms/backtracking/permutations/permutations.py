"""All permutations by backtracking with a ``used`` array.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def permutations(items: Sequence[int]) -> list[list[int]]:
    """Return all ``len(items)!`` arrangements of ``items``.

    At each depth choose an unused *position* in increasing index order, mark it used,
    recurse, then unmark it (the backtracking step). The output is therefore in
    lexicographic order of the index sequences: for ``[3, 1, 2]`` it starts
    ``[3, 1, 2], [3, 2, 1], [1, 3, 2]``. Equal values are not merged, so ``[1, 1, 2]``
    gives 6 lists. ``[]`` gives ``[[]]`` (one empty arrangement).

    Complexity: O(n * n!) time (n! leaves, each copied in O(n)), O(n) extra space
    plus the output. Recursion depth is ``n``.
    """
    result: list[list[int]] = []
    current: list[int] = []
    used = [False] * len(items)

    def extend() -> None:
        if len(current) == len(items):
            result.append(list(current))  # copy: `current` is reused
            return
        for i, value in enumerate(items):
            if used[i]:
                continue
            used[i] = True
            current.append(value)
            extend()
            current.pop()
            used[i] = False

    extend()
    return result


def main() -> None:
    """List every arrangement by choose / recurse / un-choose, then a non-sequence input.

    Run from ``dsa/python``::

        python3 -m algorithms.backtracking.permutations.permutations
    """
    print("== Permutations ==")
    print(f"permutations([1, 2, 3]) -> {permutations([1, 2, 3])}")
    # Positions are permuted, not values, so equal values still give n! lists.
    print(f"permutations([1, 1, 2]) -> {len(permutations([1, 1, 2]))} lists")
    print(f"permutations([]) -> {permutations([])} (one empty arrangement)")
    try:
        permutations(None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"permutations(None) -> error: {error}")


if __name__ == "__main__":
    main()
