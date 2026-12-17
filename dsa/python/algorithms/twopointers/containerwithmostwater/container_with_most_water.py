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
