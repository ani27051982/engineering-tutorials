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


def main() -> None:
    """Try the pattern at every position, overlaps included, then the empty-pattern error.

    Run from ``dsa/python``::

        python3 -m algorithms.stringmatching.naive.naive_search
    """
    print("== Naive string search ==")
    print(f"naive_search('abracadabra', 'abra') -> {naive_search('abracadabra', 'abra')}")
    # Overlapping matches count: 'aa' occurs at 0, 1 and 2 in 'aaaa'.
    print(f"naive_search('aaaa', 'aa') -> {naive_search('aaaa', 'aa')}")
    print(f"naive_search('abc', 'abcd') -> {naive_search('abc', 'abcd')} (pattern longer than text)")
    try:
        naive_search("abc", "")
    except ValueError as error:
        print(f"naive_search('abc', '') -> error: {error}")


if __name__ == "__main__":
    main()
