"""Naive (brute-force) string search: try every alignment.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def naive_search(text: str, pattern: str) -> list[int]:
    """Return every start index (ascending, overlapping matches included) where ``pattern`` occurs in ``text``.

    Try each alignment ``i = 0 .. n - m`` and compare the window character by character,
    stopping at the first mismatch. There are ``n - m + 1`` alignments, so the last one
    starts at ``n - m``: the loop bound is ``range(n - m + 1)``. A pattern longer than the
    text has no alignment and gives ``[]``.

    Raises:
        ValueError: if ``pattern`` is empty (it would "match" at every position).

    Complexity: O(n * m) worst case (e.g. ``"aaa...a"`` vs ``"aa...ab"``), O(n) on typical
    text where mismatches come early. O(1) extra space besides the output.
    """
    if not pattern:
        raise ValueError("pattern must not be empty")
    n, m = len(text), len(pattern)
    matches: list[int] = []
    for i in range(n - m + 1):
        j = 0
        while j < m and text[i + j] == pattern[j]:
            j += 1
        if j == m:
            matches.append(i)
    return matches
