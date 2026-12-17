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


def main() -> None:
    """Measure the longest common subsequence of a few string pairs, then a non-string input.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.longestcommonsubsequence.longest_common_subsequence
    """
    print("== Longest common subsequence ==")
    # A subsequence keeps order but may skip characters: "ACE" is one of "ABCDE".
    print(f"lcs('ABCDE', 'ACE') -> {lcs('ABCDE', 'ACE')}")
    print(f"lcs('AGGTAB', 'GXTXAYB') -> {lcs('AGGTAB', 'GXTXAYB')} ('GTAB')")
    print(f"lcs('abc', 'xyz') -> {lcs('abc', 'xyz')}, lcs('', 'abc') -> {lcs('', 'abc')}")
    try:
        lcs("abc", None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"lcs('abc', None) -> error: {error}")


if __name__ == "__main__":
    main()
