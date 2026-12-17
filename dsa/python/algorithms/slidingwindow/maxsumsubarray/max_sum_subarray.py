"""Largest sum over all windows of exactly k consecutive elements (fixed-size sliding window).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def max_sum_subarray(nums: Sequence[int], k: int) -> int:
    """Return the largest sum of ``k`` consecutive elements of ``nums``. Negative numbers are allowed.

    Fixed-size sliding window: sum the first ``k`` elements, then slide one step at a
    time, adding the element that enters and subtracting the one that leaves. Each window
    costs O(1) instead of O(k).

    ``best`` starts at the first window's sum, not at 0, so an all-negative input returns
    its (negative) best window.

    Raises:
        ValueError: if ``k < 1`` or ``k > len(nums)`` (so an empty list always raises).

    Complexity: O(n) time, O(1) extra space.
    """
    if not 1 <= k <= len(nums):
        raise ValueError(f"window size must be between 1 and {len(nums)}, got {k}")
    window = sum(nums[:k])
    best = window
    for right in range(k, len(nums)):  # nums[right] enters, nums[right - k] leaves
        window += nums[right] - nums[right - k]
        if window > best:
            best = window
    return best
