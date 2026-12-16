"""Binary search on the answer: search a range of candidate answers, not an array.

The technique applies whenever a yes/no predicate over candidate answers is
monotone: false, false, ..., false, true, true, ... (or the reverse). Binary
search then finds the boundary in O(log range) predicate evaluations.
"""

from __future__ import annotations


def integer_sqrt(n: int) -> int:
    """Return ``floor(sqrt(n))`` using binary search on the answer.

    The predicate ``x * x <= n`` is true for small ``x`` and false for large
    ``x``, so we search for the last ``x`` where it holds, without ever touching
    floating point (which loses precision for large ``n``).

    Invariant: ``lo * lo <= n < hi * hi``; the loop shrinks ``[lo, hi)`` until
    only ``lo`` is left.

    Raises:
        ValueError: if ``n`` is negative.

    Complexity: O(log n) time, O(1) space.
    """
    if n < 0:
        raise ValueError("integer_sqrt of a negative number")
    lo, hi = 0, n + 1
    while hi - lo > 1:
        mid = (lo + hi) // 2
        if mid * mid <= n:
            lo = mid
        else:
            hi = mid
    return lo
