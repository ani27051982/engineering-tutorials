"""Longest substring with all characters distinct (variable-size sliding window).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def longest_substring_without_repeats(s: str) -> str:
    """Return the longest substring of ``s`` whose characters are all distinct; the leftmost one on ties.

    ``""`` gives ``""``; the length is ``len(result)``.

    Variable-size window ``s[start:i+1]`` that never contains a repeat. ``last[ch]`` is
    the most recent index of ``ch``. When ``s[i]`` was already seen *inside* the window
    (``last[ch] >= start``), the window must begin after that occurrence:
    ``start = last[ch] + 1``. An occurrence before ``start`` is outside the window and
    must not move ``start`` backwards (``"abba"``).

    The best window is replaced only on a *strictly* longer one, which keeps the leftmost.

    Complexity: O(n) time (each index enters the window once and ``start`` only moves
    forward), O(min(n, alphabet)) space for ``last``.
    """
    last: dict[str, int] = {}
    start = best_start = best_length = 0
    for i, ch in enumerate(s):
        if ch in last and last[ch] >= start:
            start = last[ch] + 1
        last[ch] = i
        if i - start + 1 > best_length:  # strict: keep the leftmost window on ties
            best_start, best_length = start, i - start + 1
    return s[best_start:best_start + best_length]


def main() -> None:
    """Grow and shrink a window to find the longest run of distinct characters, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.slidingwindow.longestsubstringwithoutrepeats.longest_substring_without_repeats
    """
    print("== Longest substring without repeating characters ==")
    for text in ("abcabcbb", "bbbbb", "pwwkew", "abba", ""):
        # On a repeat the left edge jumps past the earlier copy, never backwards ("abba").
        print(f"longest_substring_without_repeats({text!r}) -> {longest_substring_without_repeats(text)!r}")
    try:
        longest_substring_without_repeats(None)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"longest_substring_without_repeats(None) -> error: {error}")


if __name__ == "__main__":
    main()
