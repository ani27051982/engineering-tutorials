"""Length of the longest common subsequence of two strings, solved bottom-up.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def lcs(a: str, b: str) -> int:
    """Return the length of the longest common subsequence of ``a`` and ``b``.

    ``table[i][j]`` = LCS of ``a[:i]`` and ``b[:j]``. If the last characters
    match, extend the diagonal; otherwise drop one character from either side.

    Complexity: O(len(a) * len(b)) time and space.
    """
    table = [[0] * (len(b) + 1) for _ in range(len(a) + 1)]
    for i in range(1, len(a) + 1):
        for j in range(1, len(b) + 1):
            if a[i - 1] == b[j - 1]:
                table[i][j] = table[i - 1][j - 1] + 1
            else:
                table[i][j] = max(table[i - 1][j], table[i][j - 1])
    return table[len(a)][len(b)]
