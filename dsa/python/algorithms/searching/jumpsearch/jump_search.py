"""Jump search: jump ahead in blocks of floor(sqrt(n)), then scan one block.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import math
from collections.abc import Sequence
from typing import Any, Protocol, TypeVar


class Comparable(Protocol):
    """Anything that can be ordered with ``<``.

    Each algorithm file repeats this small protocol on purpose, so that every
    lesson can be read on its own.
    """

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)


def jump_search(items: Sequence[C], target: C) -> int:
    """Return the LEFTMOST index of ``target`` in sorted ``items``, or -1.

    1. ``step = floor(sqrt(n))`` (integer square root, at least 1 for ``n >= 1``).
    2. Jump block by block while the LAST element of the current block
       ``items[end - 1]`` is still smaller than ``target``.
    3. Scan the block ``[prev, min(end, n))`` left to right: return the first
       index equal to ``target``; stop with -1 at the first larger element.

    Invariant: every element before ``prev`` is ``< target`` (we only jumped past
    blocks whose last, hence largest, element was smaller). So the first block
    whose last element is ``>= target`` is the only one that can hold the leftmost
    copy, and scanning it from the left finds exactly that copy.

    Why sqrt(n): with block size ``m`` the cost is about ``n / m`` jumps plus ``m``
    scan steps, which is smallest for ``m = sqrt(n)``.

    Complexity: O(sqrt n) time, O(1) space. Requires ascending input.
    """
    n = len(items)
    if n == 0:
        return -1
    step = math.isqrt(n)  # exact integer sqrt, no floating point
    prev, end = 0, step
    while end < n and items[end - 1] < target:
        prev, end = end, end + step
    for i in range(prev, min(end, n)):
        if target < items[i]:
            return -1  # passed the place where target would be
        if not items[i] < target:
            return i  # neither smaller nor larger: equal
    return -1


def main() -> None:
    """Jump ahead in sqrt(n) blocks, then scan one block: hits, duplicates, misses, a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.searching.jumpsearch.jump_search
    """
    print("== Jump search ==")
    items = [0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89]
    # n = 12, so blocks of isqrt(12) = 3: block ends 1, 5, 21 are compared, then [8, 13, 21] is scanned.
    print(f"jump_search({items}, 21) -> {jump_search(items, 21)}")
    print(f"jump_search({items}, 1) -> {jump_search(items, 1)} (leftmost duplicate)")
    print(
        f"jump_search({items}, 4) -> {jump_search(items, 4)}, "
        f"jump_search({items}, 100) -> {jump_search(items, 100)}"
    )
    print(f"jump_search([], 1) -> {jump_search([], 1)}")
    try:
        jump_search([1, 2, 3], "2")
    except TypeError as error:
        print(f"jump_search([1, 2, 3], '2') -> error: {error}")


if __name__ == "__main__":
    main()
