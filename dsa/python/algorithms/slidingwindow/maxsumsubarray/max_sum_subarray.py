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


def main() -> None:
    """Slide a fixed window to find the best sum of k neighbours, then a window that is too big.

    Run from ``dsa/python``::

        python3 -m algorithms.slidingwindow.maxsumsubarray.max_sum_subarray
    """
    print("== Maximum sum of k consecutive elements ==")
    nums = [2, 1, 5, 1, 3, 2]
    # Each slide adds the entering element and subtracts the leaving one: O(1) per step.
    print(f"max_sum_subarray({nums}, 3) -> {max_sum_subarray(nums, 3)} (5 + 1 + 3)")
    print(
        f"max_sum_subarray([-3, -1, -2], 2) -> {max_sum_subarray([-3, -1, -2], 2)} "
        "(all negative: start from the first window, not 0)"
    )
    print(f"max_sum_subarray({nums}, 6) -> {max_sum_subarray(nums, 6)} (the whole list)")
    try:
        max_sum_subarray(nums, 7)
    except ValueError as error:
        print(f"max_sum_subarray({nums}, 7) -> error: {error}")


if __name__ == "__main__":
    main()
