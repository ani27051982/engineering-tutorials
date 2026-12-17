"""Three sum: all distinct value triplets with a given sum, by sorting plus two pointers.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def three_sum(nums: Sequence[int], target: int) -> list[list[int]]:
    """Return every distinct value triplet ``[a, b, c]`` (from three different positions) with ``a + b + c == target``.

    Each triplet is sorted (``a <= b <= c``), the list is sorted lexicographically and
    holds no duplicates. Fewer than three numbers give ``[]``.

    1. Sort a copy.
    2. Fix the smallest member ``a = values[i]``; skip ``i`` if ``values[i] == values[i-1]``
       (the same ``a`` would repeat the same triplets).
    3. Pair-sum the rest with two pointers ``lo = i + 1`` and ``hi = n - 1``: a sum that is
       too small moves ``lo`` right, too big moves ``hi`` left (see the pair-sum lesson for
       why no pair is skipped). On a hit, record it, move ``lo`` past every copy of its
       value and step ``hi`` left, so the same ``(b, c)`` is not reported twice.

    Since ``i`` increases and ``lo`` only grows for a fixed ``i``, triplets come out
    already in lexicographic order.

    Complexity: O(n^2) time (n fixed values x O(n) two-pointer scan; the sort is
    O(n log n)), O(n) space for the sorted copy.
    """
    values = sorted(nums)
    n = len(values)
    triplets: list[list[int]] = []
    for i in range(n - 2):
        if i > 0 and values[i] == values[i - 1]:
            continue
        lo, hi = i + 1, n - 1
        while lo < hi:
            total = values[i] + values[lo] + values[hi]
            if total < target:
                lo += 1
            elif total > target:
                hi -= 1
            else:
                triplets.append([values[i], values[lo], values[hi]])
                lo += 1
                while lo < hi and values[lo] == values[lo - 1]:
                    lo += 1
                hi -= 1
    return triplets


def main() -> None:
    """Find every distinct triplet with a given sum: sort, fix one value, pair-sum the rest.

    Run from ``dsa/python``::

        python3 -m algorithms.twopointers.threesum.three_sum
    """
    print("== Three sum ==")
    nums = [-1, 0, 1, 2, -1, -4]
    # Skipping repeated values keeps [-1, 0, 1] from being reported twice.
    print(f"three_sum({nums}, 0) -> {three_sum(nums, 0)}")
    print(f"three_sum([0, 0, 0, 0], 0) -> {three_sum([0, 0, 0, 0], 0)}")
    print(f"three_sum([1, 2], 3) -> {three_sum([1, 2], 3)} (fewer than three numbers)")
    try:
        three_sum([1, "2", 3], 6)  # type: ignore[list-item]
    except TypeError as error:
        print(f"three_sum([1, '2', 3], 6) -> error: {error}")


if __name__ == "__main__":
    main()
