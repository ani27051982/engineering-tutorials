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


def main() -> None:
    """Pick the most non-overlapping activities by earliest finish, then an invalid activity.

    Run from ``dsa/python``::

        python3 -m algorithms.greedy.activityselection.activity_selection
    """
    print("== Activity selection ==")
    activities = [[1, 4], [3, 5], [0, 6], [5, 7], [3, 9], [5, 9], [6, 10], [8, 11], [8, 12], [2, 14],
                  [12, 16]]
    # Always take the compatible activity that FINISHES first: it leaves the most room for the rest.
    picked = activity_selection(activities)
    print(f"activity_selection({activities}) -> indices {picked}")
    print(f"  chosen intervals -> {[activities[i] for i in picked]}")
    # Touching intervals do not overlap: [1, 2] and [2, 3] can both be scheduled.
    print(
        f"activity_selection([[1, 2], [2, 3]]) -> {activity_selection([[1, 2], [2, 3]])}, "
        f"activity_selection([]) -> {activity_selection([])}"
    )
    try:
        activity_selection([[5, 1]])
    except ValueError as error:
        print(f"activity_selection([[5, 1]]) -> error: {error}")


if __name__ == "__main__":
    main()
