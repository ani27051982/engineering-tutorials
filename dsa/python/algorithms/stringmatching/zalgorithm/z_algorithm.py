"""Z-algorithm: longest common prefix of a string with each of its suffixes, in linear time.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


def z_array(s: str) -> list[int]:
    """Return ``z`` where ``z[i]`` is the length of the longest common prefix of ``s`` and ``s[i:]``.

    By this definition ``z[0] = len(s)`` (the whole string matches itself); ``""`` gives ``[]``.
    Example: ``"aabxaab"`` gives ``[7, 1, 0, 0, 3, 1, 0]``.

    Keep the *Z-box* ``[left, right)``: the rightmost segment found so far that matches a
    prefix of ``s``. For ``i`` inside it, ``s[i:right]`` equals ``s[i-left:right-left]``,
    so ``z[i]`` is at least ``min(right - i, z[i - left])``; only characters beyond
    ``right`` still need comparing.

    Complexity: O(n) time (every successful comparison pushes ``right`` forward), O(n) space.
    """
    n = len(s)
    z = [0] * n
    if n:
        z[0] = n
    left = right = 0
    for i in range(1, n):
        if i < right:
            z[i] = min(right - i, z[i - left])  # reuse what the Z-box already proved
        while i + z[i] < n and s[z[i]] == s[i + z[i]]:
            z[i] += 1
        if i + z[i] > right:
            left, right = i, i + z[i]
    return z


def z_search(text: str, pattern: str) -> list[int]:
    """Return every start index (ascending, overlapping included) where ``pattern`` occurs in ``text``.

    Build the Z-array of ``pattern + text``. Position ``i >= m`` corresponds to text index
    ``i - m``, and the pattern starts there exactly when ``z[i] >= m``.

    The textbook version puts a separator such as ``$`` between the two strings so that
    ``z`` never exceeds ``m``; that breaks if the text can contain ``$``. Testing
    ``z[i] >= m`` (instead of ``== m``) needs no separator, so any text works.

    Raises:
        ValueError: if ``pattern`` is empty.

    Complexity: O(n + m) time and space.
    """
    if not pattern:
        raise ValueError("pattern must not be empty")
    m = len(pattern)
    z = z_array(pattern + text)
    return [i - m for i in range(m, m + len(text) - m + 1) if z[i] >= m]


def main() -> None:
    """Show the Z-array and a search on the Z-array of pattern + text, then an empty pattern.

    Run from ``dsa/python``::

        python3 -m algorithms.stringmatching.zalgorithm.z_algorithm
    """
    print("== Z-algorithm ==")
    # z[i] = length of the longest prefix of the string that also starts at i.
    print(f"z_array('aabxaab') -> {z_array('aabxaab')}")
    # No separator needed: a match is any text position whose z-value reaches len(pattern).
    print(f"z_search('baabaa', 'aab') -> {z_search('baabaa', 'aab')}")
    print(f"z_search('aaaa', 'aa') -> {z_search('aaaa', 'aa')} (overlaps included)")
    print(f"z_array('') -> {z_array('')}")
    try:
        z_search("abc", "")
    except ValueError as error:
        print(f"z_search('abc', '') -> error: {error}")


if __name__ == "__main__":
    main()
