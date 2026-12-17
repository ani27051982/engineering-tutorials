"""Fractional knapsack: items may be split, so greedy by value per unit of weight is optimal.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence
from functools import cmp_to_key


def fractional_knapsack(weights: Sequence[int], values: Sequence[int], capacity: int) -> float:
    """Return the largest total value that fits in ``capacity`` when any fraction of an item may be taken.

    Greedy rule: take items in order of value per unit weight (``values[i] / weights[i]``),
    highest first, each as fully as the remaining room allows. Exchange argument: if an
    optimal load held some weight of a worse-ratio item while a better-ratio item was not
    used up, swapping that weight for the better item would not lose value.

    Ratios are compared exactly by cross-multiplication (``v_i * w_j`` vs ``v_j * w_i``)
    instead of floats, so two equal ratios are really equal. Ties keep the lower index
    (the total does not depend on it). The only float arithmetic is the final fraction
    ``values[i] * take / weights[i]``, true division, so 1/3 of an item counts as 3.333...

    Raises:
        ValueError: if the lists differ in length, ``capacity < 0``, a weight is ``<= 0``
            or a value is ``< 0``. Empty input or ``capacity == 0`` gives ``0.0``.

    Complexity: O(n log n) time for the sort, O(n) space.
    """
    if len(weights) != len(values):
        raise ValueError("weights and values must have the same length")
    if capacity < 0:
        raise ValueError("capacity must be non-negative")
    if any(w <= 0 for w in weights):
        raise ValueError("weights must be positive")
    if any(v < 0 for v in values):
        raise ValueError("values must be non-negative")

    def by_ratio_descending(i: int, j: int) -> int:
        """Order item ``i`` before ``j`` when its ratio is larger; lower index first on ties."""
        left, right = values[i] * weights[j], values[j] * weights[i]
        if left != right:
            return -1 if left > right else 1
        return i - j

    total, room = 0.0, capacity
    for i in sorted(range(len(weights)), key=cmp_to_key(by_ratio_descending)):
        if room == 0:
            break
        take = min(weights[i], room)
        total += values[i] * take / weights[i]
        room -= take
    return total


def main() -> None:
    """Fill a knapsack by best value per weight, splitting the last item, then a zero weight.

    Run from ``dsa/python``::

        python3 -m algorithms.greedy.fractionalknapsack.fractional_knapsack
    """
    print("== Fractional knapsack ==")
    weights, values = [10, 20, 30], [60, 100, 120]
    # Ratios 6, 5, 4: take all of the first two (weight 30), then 20/30 of the third.
    print(f"fractional_knapsack({weights}, {values}, 50) -> {fractional_knapsack(weights, values, 50)}")
    # Being allowed to split items is exactly why greedy is optimal here but not for 0/1 knapsack.
    print(
        f"fractional_knapsack({weights}, {values}, 100) -> {fractional_knapsack(weights, values, 100)} "
        "(everything fits)"
    )
    print(f"fractional_knapsack({weights}, {values}, 0) -> {fractional_knapsack(weights, values, 0)}")
    try:
        fractional_knapsack([0, 5], [10, 20], 5)
    except ValueError as error:
        print(f"fractional_knapsack([0, 5], [10, 20], 5) -> error: {error}")


if __name__ == "__main__":
    main()
