"""Activity selection: the most non-overlapping intervals, earliest finish first.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Sequence


def activity_selection(activities: Sequence[Sequence[int]]) -> list[int]:
    """Return the original indices of a largest set of mutually compatible activities, in pick order.

    Each activity is ``[start, finish]`` with ``start <= finish`` (zero-length and negative
    times are fine). Two activities are compatible when the later one starts at or after
    the earlier one finishes: touching intervals do not overlap.

    Greedy rule: always take the compatible activity that **finishes first**. Exchange
    argument: any optimal schedule can swap its first activity for the earliest-finishing
    one without creating an overlap, because that one ends no later and so leaves at
    least as much room for the rest.

    Order (makes the answer unique): indices sorted by ``(finish, start, index)``. The
    first activity is always taken; afterwards an activity is taken when
    ``start >= last chosen finish``. Picks come out in increasing finish time.

    Raises:
        ValueError: if any activity has ``start > finish``.

    Complexity: O(n log n) time for the sort, O(n) space.
    """
    for start, finish in activities:
        if start > finish:
            raise ValueError(f"activity starts after it finishes: [{start}, {finish}]")
    order = sorted(range(len(activities)), key=lambda i: (activities[i][1], activities[i][0], i))
    chosen: list[int] = []
    last_finish = 0
    for i in order:
        start, finish = activities[i]
        if not chosen or start >= last_finish:  # >=: touching activities are compatible
            chosen.append(i)  # the ORIGINAL index, not the position in `order`
            last_finish = finish
    return chosen
