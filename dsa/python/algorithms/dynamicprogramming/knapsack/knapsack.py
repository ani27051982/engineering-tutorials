"""0/1 knapsack (each item at most once), solved bottom-up with a single row.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def knapsack(weights: Sequence[int], values: Sequence[int], capacity: int) -> int:
    """Return the best total value of items fitting in ``capacity`` (each item at most once).

    One-row table: ``best[c]`` = best value with capacity ``c`` using the items
    seen so far. Capacities are visited from high to low so that ``best[c - w]``
    still refers to the previous item row; going upward would let one item be
    taken twice (that would be the *unbounded* knapsack).

    Raises:
        ValueError: if the lists differ in length, or a weight/capacity is negative.

    Complexity: O(n * capacity) time, O(capacity) space.
    """
    if len(weights) != len(values):
        raise ValueError("weights and values must have the same length")
    if capacity < 0 or any(w < 0 for w in weights):
        raise ValueError("weights and capacity must be non-negative")
    best = [0] * (capacity + 1)
    for w, v in zip(weights, values):
        for c in range(capacity, w - 1, -1):
            best[c] = max(best[c], best[c - w] + v)
    return best[capacity]
