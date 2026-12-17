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
