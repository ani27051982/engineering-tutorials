"""Interpolation search: guess the position from the values, like opening a phone book at "S".

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def interpolation_search(items: Sequence[int], target: int) -> int:
    """Return the LEFTMOST index of ``target`` in sorted integer ``items``, or -1.

    Keep ``[lo, hi]`` with ``items[lo] <= target <= items[hi]`` (otherwise target
    cannot be inside: stop). Probe where target "should" be if the values grew
    linearly::

        pos = lo + (target - items[lo]) * (hi - lo) // (items[hi] - items[lo])

    The numerator is >= 0 and the denominator > 0, so floor division and the
    truncating division of Java/C/Go agree. If ``items[lo] == items[hi]`` the
    whole range equals target (it is squeezed between them): probe ``lo`` and
    avoid dividing by zero. On a hit, step left over equal values to return the
    leftmost copy (equal values are contiguous in sorted data).
    Otherwise move ``lo = pos + 1`` or ``hi = pos - 1`` like binary search.

    Complexity: O(log log n) expected on uniformly spread values, O(n) worst
    (e.g. powers of two, where the linear guess is always far off); O(1) space.
    Integers only: the probe needs arithmetic on values. In fixed-width
    languages compute the product in 64 bits.
    """
    lo, hi = 0, len(items) - 1
    while lo <= hi and items[lo] <= target <= items[hi]:
        if items[hi] == items[lo]:
            pos = lo  # all equal to target; also avoids a division by zero
        else:
            pos = lo + (target - items[lo]) * (hi - lo) // (items[hi] - items[lo])
        if items[pos] == target:
            while pos > 0 and items[pos - 1] == target:
                pos -= 1  # walk back to the leftmost copy
            return pos
        if items[pos] < target:
            lo = pos + 1
        else:
            hi = pos - 1
    return -1
