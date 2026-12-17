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


def main() -> None:
    """Solve 0/1 knapsack where greedy-by-ratio fails, show edge cases, then mismatched inputs.

    Run from ``dsa/python``::

        python3 -m algorithms.dynamicprogramming.knapsack.knapsack
    """
    print("== 0/1 knapsack ==")
    weights, values = [1, 3, 4, 5], [1, 4, 5, 7]
    # Best is the items of weight 3 + 4 (value 9); picking by value/weight ratio first
    # would take the items of weight 5 + 1 (value 8).
    print(f"knapsack({weights}, {values}, 7) -> {knapsack(weights, values, 7)}")
    print(f"knapsack({weights}, {values}, 0) -> {knapsack(weights, values, 0)} (nothing fits)")
    print(f"knapsack([], [], 10) -> {knapsack([], [], 10)}")
    try:
        knapsack([1, 2], [3], 5)
    except ValueError as error:
        print(f"knapsack([1, 2], [3], 5) -> error: {error}")


if __name__ == "__main__":
    main()
