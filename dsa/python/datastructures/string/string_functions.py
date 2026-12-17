"""Classic string exercises: reverse words, anagram check, run-length encoding, longest common prefix.

Each function is short, but each one has a well-known trap, documented next to it.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def reverse_words(s: str) -> str:
    """Return the words of ``s`` in reverse order, joined by single spaces. O(n).

    A word is a maximal run of characters other than the space ``' '``; only
    ``' '`` separates words (a tab is part of a word). Leading, trailing and
    repeated spaces disappear: ``"  a   b "`` gives ``"b a"``.

    ``s.split(" ")`` would keep empty strings between repeated spaces, so they
    are filtered out. (``s.split()`` with no argument would also split on tabs
    and newlines, which this contract does not want.)
    """
    words = [word for word in s.split(" ") if word]
    words.reverse()
    return " ".join(words)


def is_anagram(a: str, b: str) -> bool:
    """Return ``True`` if ``a`` and ``b`` contain exactly the same characters, counted. O(n).

    Case-sensitive, and spaces and punctuation count like any other character
    (``"Listen"`` and ``"silent"`` are NOT anagrams here). One count table is
    incremented for ``a`` and decremented for ``b``: O(n) instead of the
    O(n log n) "sort both and compare".
    """
    if len(a) != len(b):
        return False
    counts: dict[str, int] = {}
    for char in a:
        counts[char] = counts.get(char, 0) + 1
    for char in b:
        remaining = counts.get(char, 0) - 1
        if remaining < 0:
            return False
        counts[char] = remaining
    return True


def _is_digit(char: str) -> bool:
    """ASCII digit test (``str.isdigit`` also accepts characters such as ``'²'``)."""
    return "0" <= char <= "9"


def rle_encode(s: str) -> str:
    """Run-length encode: every run becomes its decimal count followed by the character. O(n).

    Counts of 1 are written too: ``"aaabcc"`` gives ``"3a1b2c"``, twelve ``a``
    give ``"12a"``. Skipping the 1 would make ``"ab"`` encode to ``"ab"``, which
    the decoder could not tell apart from a malformed input.

    Raises:
        ValueError: if ``s`` contains a digit (``"3"`` would encode to ``"13"``,
            which decodes back to a run of thirteen... nothing).
    """
    if any(_is_digit(char) for char in s):
        raise ValueError("strings containing digits cannot be run-length encoded")
    pieces: list[str] = []
    i = 0
    while i < len(s):
        j = i
        while j < len(s) and s[j] == s[i]:
            j += 1
        pieces.append(f"{j - i}{s[i]}")
        i = j
    return "".join(pieces)


def rle_decode(s: str) -> str:
    """Decode the output of :func:`rle_encode`. O(length of the result).

    Grammar: ``([1-9][0-9]* non-digit)*``. Counts may have several digits
    (``"12a"`` is twelve ``a``); adjacent runs of the same character are fine
    (``"2a1a"`` gives ``"aaa"``).

    Raises:
        ValueError: on a missing count (``"a"``), a count of 0 or with a
            leading zero (``"0a"``, ``"01a"``), or trailing digits (``"2a3"``).
    """
    pieces: list[str] = []
    i = 0
    while i < len(s):
        if not _is_digit(s[i]) or s[i] == "0":
            raise ValueError(f"expected a count starting with 1-9 at position {i}")
        j = i
        while j < len(s) and _is_digit(s[j]):
            j += 1
        if j == len(s):
            raise ValueError("count without a character at the end")
        pieces.append(s[j] * int(s[i:j]))
        i = j + 1
    return "".join(pieces)


def longest_common_prefix(strings: Sequence[str]) -> str:
    """Return the longest prefix shared by every string (``""`` for an empty list). O(total length).

    Vertical scan: compare column by column against the first string and stop
    at the first mismatch or at the end of the shortest string. Case-sensitive.
    """
    if not strings:
        return ""
    first = strings[0]
    for column, char in enumerate(first):
        for other in strings[1:]:
            if column >= len(other) or other[column] != char:
                return first[:column]
    return first
