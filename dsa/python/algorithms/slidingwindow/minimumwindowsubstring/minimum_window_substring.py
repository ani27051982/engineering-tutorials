"""Minimum window substring: shortest window of s containing all of t (with multiplicity).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections import Counter


def minimum_window_substring(s: str, t: str) -> str:
    """Return the shortest substring of ``s`` that contains every character of ``t``, counting repeats.

    ``t = "aa"`` needs two ``a``. Case-sensitive. Leftmost among equally short windows.
    Returns ``""`` if no window exists or ``t`` is empty.

    Expand-then-shrink window:

    * ``need[ch]`` = how many more ``ch`` the window still needs (negative = surplus);
      ``missing`` = total characters still needed (starts at ``len(t)``).
    * Move ``right`` forward; adding ``s[right]`` reduces ``missing`` only if that
      character was still needed.
    * While ``missing == 0`` the window is valid: record it if strictly shorter, then drop
      ``s[left]`` and move ``left`` forward; if that removed a needed character the window
      becomes invalid and expansion resumes.

    Complexity: O(len(s) + len(t)) time (each index enters and leaves once),
    O(alphabet) space.
    """
    if not t:
        return ""
    need = Counter(t)
    missing = len(t)
    best_left, best_right = 0, -1  # empty until a valid window is found
    left = 0
    for right, ch in enumerate(s):
        if need[ch] > 0:
            missing -= 1
        need[ch] -= 1
        while missing == 0:
            if best_right < 0 or right - left < best_right - best_left:  # strictly shorter
                best_left, best_right = left, right
            need[s[left]] += 1
            if need[s[left]] > 0:  # we just gave up a character the window needed
                missing += 1
            left += 1
    return s[best_left:best_right + 1]


def main() -> None:
    """Find the shortest window holding every required character, repeats included, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.slidingwindow.minimumwindowsubstring.minimum_window_substring
    """
    print("== Minimum window substring ==")
    # Expand right until the window covers t, then shrink from the left while it still does.
    print(
        "minimum_window_substring('ADOBECODEBANC', 'ABC') -> "
        f"{minimum_window_substring('ADOBECODEBANC', 'ABC')!r}"
    )
    # Repeats count: t = 'aa' needs two a's.
    print(f"minimum_window_substring('a', 'aa') -> {minimum_window_substring('a', 'aa')!r} (no window)")
    print(f"minimum_window_substring('abc', '') -> {minimum_window_substring('abc', '')!r}")
    try:
        minimum_window_substring(None, "a")  # type: ignore[arg-type]
    except TypeError as error:
        print(f"minimum_window_substring(None, 'a') -> error: {error}")


if __name__ == "__main__":
    main()
