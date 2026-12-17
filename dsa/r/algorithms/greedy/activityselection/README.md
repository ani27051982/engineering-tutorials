# Activity selection (R)

File: [`activity_selection.R`](activity_selection.R) · function `activity_selection(activities)`

## What it is
Given activities `[start, finish]`, choose the largest number that do not
overlap (one room, one person). Touching is fine: `[1, 2]` and `[2, 3]` are
compatible. The result is the list of **original** 0-based indices in the
order they were picked.

## How it works
1. Sort the positions by `(finish, start, index)`. The two tie-breakers make
   the answer unique, so all six languages agree.
2. Walk the sorted list; take an activity when its start is `>=` the finish
   of the last one taken (the first one is always taken).
3. Why earliest finish? Exchange argument: in any optimal schedule, swap the
   first activity for the one that finishes earliest; it ends no later, so
   everything after it still fits. Repeat for the rest.

## Complexity
| | Time | Space |
|---|---|---|
| `activity_selection` | O(n log n) (sort) | O(n) |

## When to use it
Booking one resource (a room, a machine, a court) for as many requests as
possible; the first step of interval scheduling problems.

## When not to
When activities have *weights* (profits) and you want the best total, greedy
fails: use weighted interval scheduling (DP + binary search). With several
rooms, use interval partitioning (a min-heap of finish times).

## API
`activity_selection(activities)`: 0-based original indices as a numeric
vector, `numeric(0)` for no activities. `activities` is a list of
`c(start, finish)` pairs or a two-column matrix; negative and zero-length
activities are allowed. `tutorial_value_error` if a start is after its finish.

## Usage
```r
source("load_all.R")
activity_selection(list(c(1, 4), c(3, 5), c(0, 6), c(5, 7), c(8, 11)))  # 0 3 4
activity_selection(rbind(c(1, 2), c(2, 3)))                             # 0 1
```

## Common mistakes
* Sorting by start time or by duration: both can be beaten.
* Strict `>` instead of `>=`: touching activities wrongly conflict.
* Returning indices into the sorted list instead of the original ones.
* Ignoring the `(start, index)` tie-break, so ties depend on the sort used.

## How to run
[`activity_selection.R`](activity_selection.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/greedy/activityselection/activity_selection.R
```

## Related lessons
* [jobsequencing](../jobsequencing/README.md): another scheduling greedy.
* [mergesort](../../sorting/mergesort/README.md): stable sorting, which the tie-break relies on.
