"""The two-pointer technique.

Keep two indexes and move them according to a rule that provably never skips
an answer. This replaces an O(n^2) "try every pair" loop with a single O(n)
pass. Two shapes appear here:

* **opposite ends**, moving towards each other (``pair_sum``, ``is_palindrome``,
  ``max_area``);
* **slow/fast**, both moving forward (``remove_duplicates``).
"""

from __future__ import annotations

from collections.abc import Sequence


def pair_sum(sorted_items: Sequence[int], target: int) -> list[int]:
    """Return ``[i, j]`` (``i < j``) with ``sorted_items[i] + sorted_items[j] == target``, or ``[]``.

    Why it works: if the sum is too small, ``sorted_items[i]`` paired with the
    largest value still in play is too small, so it is too small with every
    other partner too; ``i`` can be dropped (move it right). Symmetrically, a
    sum that is too big drops ``j`` (move it left).
    Requires ascending input. Complexity: O(n) time, O(1) space.
    """
    i, j = 0, len(sorted_items) - 1
    while i < j:
        total = sorted_items[i] + sorted_items[j]
        if total == target:
            return [i, j]
        if total < target:
            i += 1
        else:
            j -= 1
    return []


def remove_duplicates(sorted_items: Sequence[int]) -> list[int]:
    """Return a NEW list with each value of sorted ``sorted_items`` kept once.

    Slow/fast pointers: ``fast`` scans every element, ``out`` (the slow side)
    grows only when ``fast`` finds a value different from the last kept one.
    The input is not modified. Complexity: O(n) time, O(n) space for the result.
    """
    out: list[int] = []
    for fast in range(len(sorted_items)):
        if not out or sorted_items[fast] != out[-1]:
            out.append(sorted_items[fast])
    return out


def _is_ascii_alnum(ch: str) -> bool:
    """``True`` for ``[A-Za-z0-9]`` only; ``str.isalnum`` alone also accepts 'é' or '٣'."""
    return ch.isascii() and ch.isalnum()


def is_palindrome(text: str) -> bool:
    """Return ``True`` if ``text`` reads the same both ways, ignoring case and non-alphanumerics.

    Only ASCII letters and digits count, so ``"No 'x' in Nixon"`` is a
    palindrome. An empty or all-punctuation string is a palindrome.
    Complexity: O(n) time, O(1) space (no cleaned copy is built).
    """
    i, j = 0, len(text) - 1
    while i < j:
        if not _is_ascii_alnum(text[i]):
            i += 1
        elif not _is_ascii_alnum(text[j]):
            j -= 1
        elif text[i].lower() != text[j].lower():
            return False
        else:
            i += 1
            j -= 1
    return True


def max_area(heights: Sequence[int]) -> int:
    """Container with most water: max of ``(j - i) * min(h[i], h[j])`` over pairs.

    Start with the widest pair. Moving the *taller* wall inward can only
    shrink the width without raising the limiting (shorter) wall, so it can
    never help; therefore always move the shorter one.
    Complexity: O(n) time, O(1) space.
    """
    i, j = 0, len(heights) - 1
    best = 0
    while i < j:
        best = max(best, (j - i) * min(heights[i], heights[j]))
        if heights[i] < heights[j]:
            i += 1
        else:
            j -= 1
    return best
