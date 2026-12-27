# Job sequencing with deadlines

## What it is
Each job `(id, deadline, profit)` takes one unit of time and pays its profit only if it
finishes by its deadline. One job runs at a time. Choose and order jobs to maximise
the total profit.

```python
job_sequencing(jobs: Sequence[tuple[str, int, int]]) -> JobSchedule
# {"profit": int, "count": int, "schedule": [ids in slot order]}
```

Raises `ValueError` for a `deadline < 1` or a `profit < 0`. Zero-profit jobs are allowed
and get scheduled when a slot is free. `[]` gives `{"profit": 0, "count": 0, "schedule": []}`.

## How it works
1. Slots are `1 .. max deadline`; slot `t` can hold a job with `deadline >= t`.
2. Sort the jobs by profit, highest first (ties: input order).
3. Put each job in the **latest** free slot `t <= deadline`; skip it if none is free.
4. `schedule` = ids of the filled slots in slot order; `count` = its length;
   `profit` = the sum of their profits.

**Why latest?** A job with a late deadline placed early would block a slot a tighter job
needs. In the `latest free slot` case (`a:4/20, b:1/10, c:1/40, d:1/30`), `c` takes slot 1,
`a` takes slot 4: profit 60. Placing `a` in slot 1 would leave `c` nowhere.

**Why highest profit first?** The sets of jobs that can all meet their deadlines form a
matroid, and for matroids "add the heaviest element that keeps the set feasible" is optimal.

Example `a:2/100, b:1/19, c:2/27, d:1/25, e:3/15` → schedule `c, a, e`, profit 142.

## Complexity
| Version | Time | Space |
|---|---|---|
| linear slot scan (this code) | O(n log n + n · D) | O(n + D) |
| disjoint-set "next free slot" | O(n log n + n · α(n)) | O(n + D) |

`D` = maximum deadline.

## When to use it
* Unit-time tasks with deadlines and rewards (ad slots, single-machine batch jobs).
* Not when jobs have different lengths: that becomes weighted interval scheduling or
  knapsack-like DP (and is NP-hard in general with arbitrary lengths and deadlines).

## Usage
```python
from algorithms.greedy.jobsequencing import job_sequencing

jobs = [("a", 2, 100), ("b", 1, 19), ("c", 2, 27), ("d", 1, 25), ("e", 3, 15)]
assert job_sequencing(jobs) == {"profit": 142, "count": 3, "schedule": ["c", "a", "e"]}
```

## Common mistakes
* Earliest free slot instead of latest: blocks tighter jobs and loses profit.
* Sorting by deadline instead of profit.
* A 0-indexed slot array where deadline 1 maps to "slot 0" and the bounds drift by one.

## How to run
Run the demo in `main()` at the end of `job_sequencing.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.greedy.jobsequencing.job_sequencing
```

## Related lessons
[Activity selection](../activityselection/README.md), disjoint set in
`datastructures/disjointset` (the fast slot finder).
