# Activity selection (`ActivitySelection`)

Given activities `[start, finish]`, choose as many as possible so that no two overlap. An
activity may start exactly when the previous one finishes (touching is allowed).

## How it works
1. Sort the activity indices by `(finish, start, index)`.
2. Walk them in that order, remembering the finish time of the last activity taken.
3. Take an activity when its `start >= lastFinish`; the first one is always taken.
4. Return the **original** indices in pick order (increasing finish time).

**Why earliest finish is safe:** take any optimal schedule and replace its first activity by
the one that finishes earliest overall. That one ends no later, so everything after it still
fits, and the count is unchanged. Repeat the argument on the rest.

## Complexity
| Time | Space |
|---|---|
| O(n log n) (the sort; the scan is O(n)) | O(n) |

## When to use it
- Booking one room, one machine or one person for the most meetings/jobs.
- Not for weighted intervals (each activity has a value): that needs DP over sorted intervals.
- Not for several rooms (use a heap of room end times, "meeting rooms II").

## Usage
```java
import algorithms.greedy.activityselection.ActivitySelection;

int[][] acts = {{1, 4}, {3, 5}, {0, 6}, {5, 7}, {3, 9}, {5, 9}, {6, 10}, {8, 11}, {8, 12}, {2, 14}, {12, 16}};
ActivitySelection.activitySelection(acts);                                 // [0, 3, 7, 10]
ActivitySelection.activitySelection(new int[][] {{1, 3}, {0, 3}, {3, 3}, {2, 3}}); // [1, 2]
```
An activity with `start > finish` throws `IllegalArgumentException`.

## Common mistakes
- Sorting by start time (one long early activity blocks many short ones) or by length (one short
  activity blocks the two longer ones it overlaps).
- Using `>` instead of `>=`, which makes touching activities incompatible.
- Returning indices into the sorted list instead of the original input.
- Ignoring the tie-break, so different (equally large) answers come back across languages.

## How to run
`ActivitySelection` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.greedy.activityselection.ActivitySelection
# or, without make:
mvn -q compile && java -cp target/classes algorithms.greedy.activityselection.ActivitySelection
```

## Related lessons
- [jobsequencing](../jobsequencing/README.md): another scheduling greedy, with deadlines and profits.
- [sorting](../../sorting/README.md): the O(n log n) step that does the real work here.
