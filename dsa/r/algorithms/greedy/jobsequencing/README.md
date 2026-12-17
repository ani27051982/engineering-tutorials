# Job sequencing with deadlines (R)

File: [`job_sequencing.R`](job_sequencing.R) · function `job_sequencing(jobs)`

## What it is
Unit-time jobs, each with a deadline and a profit; one job per time slot.
Slot `t` (t = 1, 2, ...) can run a job whose deadline is `>= t`. Choose and
order jobs to maximise the total profit.

## How it works
1. Order jobs by profit, highest first; equal profits keep input order.
2. Put each job in the **latest free slot `t <= deadline`**; skip it if none
   is free. Using the latest slot leaves early slots for jobs with tight
   deadlines.
3. The schedule is the filled slots in slot order; `count` is its length and
   `profit` its total, which is the maximum possible.

## Complexity
| | Time | Space |
|---|---|---|
| simple slot scan (this code) | O(n log n + n·D), D = largest deadline | O(n + D) |
| with a disjoint-set "next free slot" | O(n log n) | O(n + D) |

## When to use it
Scheduling unit tasks with deadlines and rewards (ads in time slots, exams in
periods, batch jobs before a cutoff); a classic matroid greedy.

## When not to
Jobs of different lengths make the problem NP-hard (use DP or heuristics);
penalties instead of profits, or several machines, need other algorithms.

## API
`job_sequencing(jobs)`: `list(profit = , count = , schedule = <character ids>)`.
`jobs` is a list of `list(id, deadline, profit)`; zero-profit jobs are allowed
and scheduled when a slot is free. `tutorial_value_error` for a deadline `< 1`
or a negative profit. No jobs gives `list(profit = 0, count = 0, schedule = character(0))`.

## Usage
```r
source("load_all.R")
jobs <- list(list("a", 2, 100), list("b", 1, 19), list("c", 2, 27),
             list("d", 1, 25), list("e", 3, 15))
job_sequencing(jobs)   # profit 142, count 3, schedule "c" "a" "e"
```

## Common mistakes
* Putting each job in the *earliest* free slot: a later, tighter job loses its only slot.
* Sorting by deadline instead of profit.
* A 0-based slot table where deadline 1 maps to no slot (R's 1-based vectors fit slots naturally).
* Capping the slot table at n slots: the profit stays right but the slot order changes.

## How to run
[`job_sequencing.R`](job_sequencing.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/greedy/jobsequencing/job_sequencing.R
```

## Related lessons
* [activityselection](../activityselection/README.md): scheduling without profits.
* Disjoint set (datastructures/disjointset): the "next free slot" speed-up.
