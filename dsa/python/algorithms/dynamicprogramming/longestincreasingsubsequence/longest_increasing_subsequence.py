"""Longest strictly increasing subsequence: its length (patience sorting) and one canonical sequence.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from bisect import bisect_left
from collections.abc import Sequence


def lis_length(nums: Sequence[int]) -> int:
    """Return the length of the longest **strictly** increasing subsequence of ``nums``.

    Patience sorting: ``tails[k]`` is the smallest value that can end an increasing
    subsequence of length ``k + 1`` among the elements seen so far.

    Invariant: ``tails`` is strictly increasing, so a binary search finds where each new
    value goes. ``bisect_left`` (lower bound) finds the first tail ``>= x``:

    * no such tail: ``x`` extends the longest subsequence, append it;
    * otherwise ``x`` is a smaller (or equal) end for that length, replace the tail.

    Using ``bisect_left`` rather than ``bisect_right`` is what makes the subsequence
    *strict*: an equal value replaces a tail instead of extending past it, so
    ``[7, 7, 7]`` has length 1.

    ``tails`` is NOT itself a valid subsequence (values from different moments get
    mixed); only its length is meaningful. Use :func:`lis_sequence` for an actual answer.

    Complexity: O(n log n) time, O(n) space. (The textbook O(n^2) DP,
    ``best[i] = 1 + max(best[j] for j < i if nums[j] < nums[i])``, gives the same length.)
    """
    tails: list[int] = []
    for x in nums:
        k = bisect_left(tails, x)
        if k == len(tails):
            tails.append(x)
        else:
            tails[k] = x
    return len(tails)


def lis_sequence(nums: Sequence[int]) -> list[int]:
    """Return the canonical longest strictly increasing subsequence of ``nums``.

    Several subsequences can be longest; the canonical one is the one whose list of
    *indices* is lexicographically smallest, so every language returns the same answer.

    1. ``best[i]`` = length of the longest strictly increasing subsequence that *starts*
       at index ``i``, filled right to left:
       ``best[i] = 1 + max(best[j] for j > i if nums[j] > nums[i])`` (1 if there is none).
    2. ``need`` = the overall maximum. Scan left to right and take ``nums[i]`` as soon as
       it can still start a tail of the required length (``best[i] == need``) and is larger
       than the last value taken; then ``need -= 1``. Taking the *earliest* such index at
       every step is exactly "lexicographically smallest index list".

    Patience-sorting reconstruction also gives a longest subsequence, but a different one
    (``[2, 3, 7, 18]`` instead of ``[2, 5, 7, 101]`` for ``[10, 9, 2, 5, 3, 7, 101, 18]``),
    so it is not used here.

    Complexity: O(n^2) time, O(n) space.
    """
    n = len(nums)
    best = [1] * n
    for i in range(n - 1, -1, -1):
        for j in range(i + 1, n):
            if nums[j] > nums[i] and best[j] + 1 > best[i]:
                best[i] = best[j] + 1
    need = max(best, default=0)
    result: list[int] = []
    for i in range(n):
        if need == 0:
            break
        if best[i] == need and (not result or nums[i] > result[-1]):
            result.append(nums[i])
            need -= 1
    return result


def main() -> None:
    """Find the length and one longest strictly increasing subsequence, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.longestincreasingsubsequence.longest_increasing_subsequence
    """
    print("== Longest increasing subsequence ==")
    nums = [10, 9, 2, 5, 3, 7, 101, 18]
    print(f"lis_length({nums}) -> {lis_length(nums)}, lis_sequence -> {lis_sequence(nums)}")
    # Strictly increasing: equal values cannot both be in it.
    print(f"lis_length([7, 7, 7]) -> {lis_length([7, 7, 7])}, lis_sequence([]) -> {lis_sequence([])}")
    try:
        lis_length([1, "2", 3])  # type: ignore[list-item]
    except TypeError as error:
        print(f"lis_length([1, '2', 3]) -> error: {error}")


if __name__ == "__main__":
    main()
