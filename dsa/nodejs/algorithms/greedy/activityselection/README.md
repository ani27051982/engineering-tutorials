# Activity selection

Given activities as `[start, finish]` intervals and one room, schedule as many as possible
without overlaps.

File: [`activity-selection.js`](activity-selection.js) ·
API: `activitySelection(activities)` → original indices of the chosen activities, in pick order

## How it works
1. Sort the activity indices by finish time (ties: start time, then index, so the pick is unique).
2. Walk the sorted list; take an activity if it starts at or after the finish of the last one
   taken (`start >= lastFinish`: back-to-back activities are fine).
3. Return the indices into the *original* list, in the order they were picked.

Why it is optimal: the activity that finishes first leaves the most time for everything else.
Any optimal schedule can swap its first activity for that one without causing an overlap, so
some optimal schedule starts with the greedy choice; repeat on the remaining activities.

Example: `[[1,4],[3,5],[0,6],[5,7],[3,9],[5,9],[6,10],[8,11],[8,12],[2,14],[12,16]]`
→ `[0, 3, 7, 10]` (`[1,4]`, `[5,7]`, `[8,11]`, `[12,16]`).

## Complexity
| step | time | space |
|---|---|---|
| sort | O(n log n) | O(n) |
| scan | O(n) | O(1) |

## When to use it
- One resource, unit value per activity: meeting rooms, CPU time slots, broadcast windows.
- Not when activities have different weights/profits: that is *weighted* interval scheduling,
  which needs DP (sort by finish + binary search for the previous compatible one).
- Not for "how many rooms do I need" (interval partitioning: sort by start + min-heap).

## Usage
```js
import { activitySelection } from './activity-selection.js';

activitySelection([[1, 3], [2, 5], [3, 4]]);   // [0, 2]
activitySelection([]);                         // []
activitySelection([[4, 2]]);                   // throws RangeError
```

## Common mistakes
- Sorting by start time or by duration: both have counterexamples (one long early activity,
  or a short one that overlaps two compatible ones).
- Strict `>`: makes back-to-back activities `[1,3]`, `[3,5]` incompatible.
- Returning positions in the *sorted* list instead of the original indices.
- Ignoring the tie-break, so equal finish times pick different activities per language.

## How to run
`activity-selection.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/greedy/activityselection/activity-selection.js
```

## Related lessons
[jobsequencing](../jobsequencing/README.md), [fractionalknapsack](../fractionalknapsack/README.md),
[mergesort](../../sorting/mergesort/README.md).
