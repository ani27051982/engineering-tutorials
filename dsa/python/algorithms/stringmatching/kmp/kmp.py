"""Knuth-Morris-Pratt string search and its prefix (failure) function.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def prefix_function(pattern: str) -> list[int]:
    """Return ``pi`` where ``pi[i]`` is the length of the longest *proper* prefix of ``pattern[:i+1]`` that is also its suffix.

    "Proper" excludes the whole string, so ``pi[0] = 0``. ``""`` gives ``[]``.
    Example: ``"aabaaab"`` gives ``[0, 1, 0, 1, 2, 2, 3]``.

    ``k`` is the length of the current matched border. To extend it with ``pattern[i]``
    we need ``pattern[k] == pattern[i]``; if not, fall back to the next shorter border,
    which is ``pi[k - 1]`` (a border of a border is a border).

    Complexity: O(m) time amortised (``k`` grows by at most 1 per step, so it cannot fall
    back more than m times in total), O(m) space.
    """
    pi = [0] * len(pattern)
    k = 0
    for i in range(1, len(pattern)):
        while k > 0 and pattern[i] != pattern[k]:
            k = pi[k - 1]
        if pattern[i] == pattern[k]:
            k += 1
        pi[i] = k
    return pi


def kmp_search(text: str, pattern: str) -> list[int]:
    """Return every start index (ascending, overlapping included) where ``pattern`` occurs in ``text``.

    Scan the text once, keeping ``k`` = how many pattern characters currently match.
    On a mismatch, instead of moving the text pointer back, fall back to ``k = pi[k - 1]``:
    the longest prefix of the pattern that is still known to match. After a full match,
    also fall back (``k = pi[m - 1]``) rather than resetting to 0, so overlapping matches
    (``"aa"`` in ``"aaaa"``: 0, 1, 2) are found.

    Raises:
        ValueError: if ``pattern`` is empty.

    Complexity: O(n + m) time, O(m) space for ``pi``. The text pointer never moves back,
    so KMP also works on streams.
    """
    if not pattern:
        raise ValueError("pattern must not be empty")
    pi = prefix_function(pattern)
    m = len(pattern)
    matches: list[int] = []
    k = 0
    for i, ch in enumerate(text):
        while k > 0 and ch != pattern[k]:
            k = pi[k - 1]
        if ch == pattern[k]:
            k += 1
        if k == m:
            matches.append(i - m + 1)
            k = pi[k - 1]  # keep the longest border so overlapping matches are found
    return matches


def main() -> None:
    """Show the prefix function and a KMP search that never re-reads the text, then an empty pattern.

    Run from ``dsa/python``::

        python3 -m algorithms.stringmatching.kmp.kmp
    """
    print("== Knuth-Morris-Pratt ==")
    # pi[i] says how much of the pattern still matches after a mismatch at i + 1: no going back in the text.
    print(f"prefix_function('ababaca') -> {prefix_function('ababaca')}")
    print(f"kmp_search('abababcabababab', 'abab') -> {kmp_search('abababcabababab', 'abab')}")
    print(f"kmp_search('aaaa', 'aa') -> {kmp_search('aaaa', 'aa')} (overlaps included)")
    print(f"kmp_search('abc', 'xyz') -> {kmp_search('abc', 'xyz')}")
    try:
        kmp_search("abc", "")
    except ValueError as error:
        print(f"kmp_search('abc', '') -> error: {error}")


if __name__ == "__main__":
    main()
