"""Manacher's algorithm: the longest palindromic substring in linear time.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def manacher(s: str) -> str:
    """Return the longest palindromic substring of ``s``; the leftmost one on ties. ``""`` gives ``""``.

    1. Transform ``s`` into ``t = "#a#b#...#"``: every palindrome of ``s``, odd or even
       length, now has a single centre character in ``t``.
    2. ``p[i]`` = radius of the longest palindrome in ``t`` centred at ``i``. That radius
       equals the palindrome's length in ``s``, which starts at ``(i - p[i]) // 2``.
    3. Keep the palindrome ``[center - p[center], right]`` reaching furthest right. For
       ``i < right``, the mirror position ``2 * center - i`` has already been solved and
       its palindrome is reflected inside the big one, so ``p[i]`` starts at
       ``min(right - i, p[mirror])`` and only grows past ``right`` by direct comparison.
    4. Pick the largest radius; on equal length the smallest start.

    Bounds checks replace the usual ``^``/``$`` sentinels, so any ASCII text is safe.

    Complexity: O(n) time (``right`` only moves forward), O(n) space.
    """
    if not s:
        return ""
    t = "#" + "#".join(s) + "#"
    p = [0] * len(t)
    center = right = 0
    for i in range(len(t)):
        if i < right:
            p[i] = min(right - i, p[2 * center - i])
        while i - p[i] - 1 >= 0 and i + p[i] + 1 < len(t) and t[i - p[i] - 1] == t[i + p[i] + 1]:
            p[i] += 1
        if i + p[i] > right:
            center, right = i, i + p[i]
    best_length = best_start = 0
    for i, radius in enumerate(p):
        start = (i - radius) // 2
        if radius > best_length or (radius == best_length and start < best_start):
            best_length, best_start = radius, start
    return s[best_start:best_start + best_length]


def main() -> None:
    """Find the longest palindromic substring in linear time, ties and edge cases, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.stringmatching.manacher.manacher
    """
    print("== Manacher ==")
    # Odd and even palindromes are handled alike by working on the string with '#' between
    # letters ('#a#b#a#'), where every palindrome has odd length.
    print(f"manacher('babad') -> {manacher('babad')!r} (leftmost of 'bab' and 'aba')")
    print(f"manacher('cbbd') -> {manacher('cbbd')!r} (an even-length palindrome)")
    print(f"manacher('forgeeksskeegfor') -> {manacher('forgeeksskeegfor')!r}")
    print(f"manacher('') -> {manacher('')!r}, manacher('x') -> {manacher('x')!r}")
    try:
        manacher(12321)  # type: ignore[arg-type]
    except TypeError as error:
        print(f"manacher(12321) -> error: {error} (pass the digits as a string)")


if __name__ == "__main__":
    main()
