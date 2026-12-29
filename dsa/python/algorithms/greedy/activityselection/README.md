# Activity selection

## What it is
Given activities as `[start, finish]` intervals, pick as many as possible so that no
two overlap. Touching is allowed: `[1, 3]` and `[3, 5]` are compatible.

```python
activity_selection(activities: Sequence[Sequence[int]]) -> list[int]
```

Returns the **original indices** (0-based) of the chosen activities in pick order
(increasing finish time). Raises `ValueError` if an activity has `start > finish`.
Zero-length activities and negative times are allowed; `[]` gives `[]`.

## How it works
1. Sort the indices by `(finish, start, index)`.
2. Take the first activity.
3. Walk the rest; take an activity when its `start >= finish` of the last one taken.

**Why "earliest finish" is safe (exchange argument).** Take any optimal selection and
replace its first activity with the one that finishes earliest overall. That one ends
no later, so it cannot overlap the second activity: the selection stays valid and the
same size. Repeat the argument on what is left.

The `(start, index)` part of the key only matters for ties, but it makes the answer
unique: `[[1,3],[0,3],[3,3],[2,3]]` sorts as `1, 0, 3, 2` and gives `[1, 2]`.

## Complexity
O(n log n) time (the sort; the scan is O(n)), O(n) space for the order.

## When to use it
* Booking one room, one machine, one person: the maximum number of meetings.
* As a building block: "minimum arrows to burst balloons", "erase overlapping intervals"
  (`n - len(activity_selection(...))`).
* Not for weighted intervals (maximise total value): that needs DP with binary search.
* Not for several rooms: that is interval partitioning (sort by start + min-heap of finish times).

## Usage
```python
from algorithms.greedy.activityselection import activity_selection

assert activity_selection([[1, 4], [3, 5], [0, 6], [5, 7], [8, 9]]) == [0, 3, 4]
assert activity_selection([[1, 3], [3, 5]]) == [0, 1]   # touching is fine
```

## Common mistakes
* Sorting by start time: `[[0, 10], [1, 2], [3, 4]]` then gives one long activity instead of two.
* Sorting by length: `[[1, 5], [4, 7], [6, 10]]` then gives the short middle one instead of the
  other two.
* `>` instead of `>=`: touching activities wrongly treated as overlapping.
* Returning positions in the sorted order instead of the original indices.

## How to run
Run the demo in `main()` at the end of `activity_selection.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.greedy.activityselection.activity_selection
```

## Related lessons
[Job sequencing](../jobsequencing/README.md) (another scheduling greedy),
[merge sort](../../sorting/mergesort/README.md) (the sort underneath).
