# Activity selection (Go)

Package `tutorials/dsa/algorithms/greedy/activityselection`, file `activity_selection.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/greedy/activityselection/demo
```

## What it is

Given activities `[start, finish]` sharing one resource (a room, a machine),
choose as many as possible that do not overlap. Touching is allowed:
`[1, 3]` and `[3, 5]` are compatible.

## How it works

1. Reject any activity with `start > finish`.
2. Sort the indices by `(finish, start, index)`.
3. Walk that order and take every activity whose `start >= finish` of the
   last one taken (the first one is always taken).
4. Return the **original** indices in pick order.

Why it is optimal: the activity that finishes first leaves the most room
for the rest. Any optimal schedule can swap its first activity for it
without an overlap (exchange argument), then repeat on what is left.

## Complexity

| | Time | Space |
|---|---|---|
| `ActivitySelection` | O(n log n) | O(n) |

## When to use it

Booking a single room, scheduling jobs on one machine to maximise the
count. Not when activities have weights/values (weighted interval
scheduling needs DP) or there are several rooms (interval partitioning).

## API

```go
func ActivitySelection(activities [][2]int) ([]int, error) // ErrStartAfterFinish
```

## Usage

```go
picked, _ := activityselection.ActivitySelection([][2]int{{1, 3}, {2, 5}, {3, 5}, {6, 8}})
// picked == [0 2 3]
```

## Common mistakes

* **Sorting by start time**: a long early activity blocks everything.
* **Sorting by length**: a short activity blocks the two longer ones it
  overlaps.
* **Strict `>`**: touching activities become incompatible.
* **Returning indices into the sorted order** instead of the original ones.
* **Ignoring the tie-break**: an unstable sort on finish alone can return a
  different (equally large) set.

## Related lessons

* [Job sequencing](../jobsequencing/README.md): unit jobs with deadlines and profits.
* [Merge sort](../../sorting/mergesort/README.md): the O(n log n) sort behind the greedy.
