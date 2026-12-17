"""Container with most water, solved with two pointers moving inward.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def max_area(heights: Sequence[int]) -> int:
    """Return the max of ``(j - i) * min(heights[i], heights[j])`` over all pairs ``i < j``.

    Start with the widest pair. Moving the *taller* wall inward can only
    shrink the width without raising the limiting (shorter) wall, so it can
    never help; therefore always move the shorter one.

    Complexity: O(n) time, O(1) space.
    """
    i, j = 0, len(heights) - 1
    best = 0
    while i < j:
        best = max(best, (j - i) * min(heights[i], heights[j]))
        if heights[i] < heights[j]:
            i += 1
        else:
            j -= 1
    return best


def main() -> None:
    """Find the two walls that hold the most water by moving the shorter wall, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.twopointers.containerwithmostwater.container_with_most_water
    """
    print("== Container with most water ==")
    heights = [1, 8, 6, 2, 5, 4, 8, 3, 7]
    # Moving the TALLER wall inward can never help (width shrinks, height is capped by the shorter one).
    print(f"max_area({heights}) -> {max_area(heights)} (walls 8 and 7, width 7)")
    print(
        f"max_area([1, 1]) -> {max_area([1, 1])}, max_area([5]) -> {max_area([5])} (one wall holds nothing)"
    )
    try:
        max_area([1, None, 3])  # type: ignore[list-item]
    except TypeError as error:
        print(f"max_area([1, None, 3]) -> error: {error}")


if __name__ == "__main__":
    main()
