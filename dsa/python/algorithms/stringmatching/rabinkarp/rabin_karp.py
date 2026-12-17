"""Rabin-Karp string search with a polynomial rolling hash.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

#: Hash base: one "digit" per possible ASCII/byte value.
BASE = 256
#: Hash modulus: a prime. ``MOD * 256 + 255 < 2^53``, so every language (R doubles, JS
#: numbers included) computes exactly the same hashes.
MOD = 1_000_000_007


def rabin_karp_hash(s: str) -> int:
    """Return the polynomial hash of ``s``: ``h = (h * 256 + code(ch)) mod 1_000_000_007`` per character (Horner form).

    ``""`` hashes to 0. This exact formula is fixed by the contract so every language agrees.

    Complexity: O(len(s)) time, O(1) space.
    """
    h = 0
    for ch in s:
        h = (h * BASE + ord(ch)) % MOD
    return h


def rabin_karp_search(text: str, pattern: str) -> list[int]:
    """Return every start index (ascending, overlapping included) where ``pattern`` occurs in ``text``.

    Compare the hash of each length-``m`` window of the text with the pattern's hash.
    Sliding the window one step is O(1) with a *rolling* update: remove the leaving
    character's contribution ``code(out) * 256^(m-1)``, shift by multiplying by 256, add
    the entering character.

    Equal hashes only make a window a **candidate**: two different strings can share a
    hash (a collision), so every candidate is verified character by character before it
    is reported.

    Python's ``%`` already returns a value in ``[0, MOD)`` after the subtraction; in
    languages where ``%`` can be negative, add ``MOD`` first.

    Raises:
        ValueError: if ``pattern`` is empty.

    Complexity: O(n + m) expected time, O(n * m) worst case (every window a collision or
    a match, e.g. ``"aaaa"``/``"aa"``). O(1) extra space besides the output.
    """
    if not pattern:
        raise ValueError("pattern must not be empty")
    n, m = len(text), len(pattern)
    if m > n:
        return []
    high = pow(BASE, m - 1, MOD)  # weight of the window's first character
    pattern_hash = rabin_karp_hash(pattern)
    window_hash = rabin_karp_hash(text[:m])
    matches: list[int] = []
    for i in range(n - m + 1):
        if window_hash == pattern_hash and text[i:i + m] == pattern:  # verify the candidate
            matches.append(i)
        if i + m < n:  # roll: drop text[i], append text[i + m]
            window_hash = (window_hash - ord(text[i]) * high) % MOD
            window_hash = (window_hash * BASE + ord(text[i + m])) % MOD
    return matches


def main() -> None:
    """Compare rolling hashes and verify hits character by character, then an empty pattern.

    Run from ``dsa/python``::

        python3 -m algorithms.stringmatching.rabinkarp.rabin_karp
    """
    print("== Rabin-Karp ==")
    print(f"rabin_karp_hash('ab') -> {rabin_karp_hash('ab')} (97 * 256 + 98)")
    # The window hash is updated in O(1) per step; equal hashes are re-checked, so collisions are harmless.
    print(
        "rabin_karp_search('the cat sat on the mat', 'at') -> "
        f"{rabin_karp_search('the cat sat on the mat', 'at')}"
    )
    print(f"rabin_karp_search('aaaa', 'aa') -> {rabin_karp_search('aaaa', 'aa')} (overlaps included)")
    print(f"rabin_karp_search('', 'a') -> {rabin_karp_search('', 'a')}")
    try:
        rabin_karp_search("abc", "")
    except ValueError as error:
        print(f"rabin_karp_search('abc', '') -> error: {error}")


if __name__ == "__main__":
    main()
