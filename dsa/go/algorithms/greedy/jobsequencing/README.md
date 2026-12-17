# Job sequencing with deadlines (Go)

Package `tutorials/dsa/algorithms/greedy/jobsequencing`, file `job_sequencing.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/greedy/jobsequencing/demo
```

## What it is

Jobs each take one unit of time, have a deadline and a profit. Slot `t`
(t = 1, 2, ...) can run one job whose deadline is `>= t`. Choose and order
jobs to maximise the total profit.

## How it works

1. Validate: deadline >= 1, profit >= 0.
2. Sort jobs by profit, highest first; equal profits keep input order.
3. For each job, scan slots from its deadline down to 1 and put it in the
   **latest** free one; skip it if there is none.
4. The schedule is the filled slots read in slot order; profit is their sum.

Why latest: a slot near the deadline is useless to jobs with earlier
deadlines, while an early slot is useful to everyone. Keeping early slots
free never hurts.

## Complexity

| | Time | Space |
|---|---|---|
| `JobSequencing` (simple slot scan) | O(n log n + n * D) | O(n + D) |
| with a disjoint-set "next free slot" | O(n log n + n α(n)) | O(n + D) |

`D` is the largest deadline.

## When to use it

Unit-length tasks with hard deadlines and rewards (ad slots, single-CPU
batch jobs). Not for jobs of different lengths (that is weighted interval
scheduling / NP-hard variants).

## API

```go
type Job struct { ID string; Deadline, Profit int }
type Result struct { Profit, Count int; Schedule []string } // JSON: profit, count, schedule
func JobSequencing(jobs []Job) (Result, error) // ErrBadDeadline, ErrNegativeProfit
```

## Usage

```go
r, _ := jobsequencing.JobSequencing([]jobsequencing.Job{{"a", 2, 50}, {"b", 1, 40}})
// r.Profit == 90, r.Schedule == [b a]
```

## Common mistakes

* **Earliest free slot**: `a(2, 50)` in slot 1 blocks `b(1, 40)`.
* **Sorting by deadline** instead of by profit.
* **0-based slot array**: a deadline of 1 must map to slot 1, the first one.

## Related lessons

* [Activity selection](../activityselection/README.md)
* [Disjoint set](../../../datastructures/disjointset/README.md): the speed-up for the slot search.
