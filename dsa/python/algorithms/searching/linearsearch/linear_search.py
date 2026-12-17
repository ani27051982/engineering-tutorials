"""Linear search: look at every element in turn.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def linear_search(items: Sequence[object], target: object) -> int:
    """Return the index of the first element equal to ``target``, or -1.

    Works on unsorted data and on anything that supports ``==``.
    Complexity: O(n) time, O(1) space.
    """
    for index, value in enumerate(items):
        if value == target:
            return index
    return -1


def main() -> None:
    """Scan a list front to back: a hit, a duplicate, a miss and a mixed-type list.

    Run from ``dsa/python``::

        python3 -m algorithms.searching.linearsearch.linear_search
    """
    print("== Linear search ==")
    items = [7, 3, 9, 3, 1]
    print(f"linear_search({items}, 9) -> {linear_search(items, 9)}")
    # The scan stops at the FIRST match, so duplicates report the lowest index.
    print(f"linear_search({items}, 3) -> {linear_search(items, 3)}")
    print(f"linear_search({items}, 4) -> {linear_search(items, 4)} (not found)")
    # No ordering needed, only ==, so it works on unsorted and mixed data where binary search cannot.
    print(f"linear_search(['a', 2, None], None) -> {linear_search(['a', 2, None], None)}")
    print(f"linear_search([], 1) -> {linear_search([], 1)}")
    try:
        linear_search(None, 1)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"linear_search(None, 1) -> error: {error}")


if __name__ == "__main__":
    main()
