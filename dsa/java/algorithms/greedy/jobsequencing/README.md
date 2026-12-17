# Job sequencing with deadlines (`JobSequencing`)

Each job takes one unit of time, has a deadline and a profit. Slot `t` (`t = 1, 2, …`) can run
one job whose deadline is `>= t`. Choose and place jobs to maximise the total profit.

## How it works
1. Order jobs by profit, highest first (ties: input order).
2. For each job, scan slots from `min(deadline, maxDeadline)` down to 1 and put it in the
   **latest** free slot; if none is free, skip it.
3. Report the ids of the filled slots in slot order, their count and their total profit.

**Why the latest slot:** a job placed as late as possible leaves earlier slots for jobs with
tighter deadlines. Example: `a(deadline 2, profit 10)`, `b(deadline 1, profit 5)`: placing `a`
in slot 1 would leave no room for `b`; placing it in slot 2 lets both run.

**Why highest profit first:** the set of jobs that can be scheduled together forms a matroid, and
for matroids the greedy "best element that still fits" is optimal.

## Complexity
| Time | Space |
|---|---|
| O(n log n + n · D) with the simple slot scan (D = max deadline) | O(n + D) |

With a [disjoint-set](../../../datastructures/disjointset/README.md) whose root is "the latest
free slot at or before t", each placement is nearly O(1), for O(n log n) in total.

## When to use it
- Unit-length tasks with deadlines and rewards: ad slots, single-CPU batch jobs, homework.
- Not when jobs have different lengths (that is weighted interval scheduling or a knapsack-like DP).

## Usage
```java
import algorithms.greedy.jobsequencing.JobSequencing;
import algorithms.greedy.jobsequencing.JobSequencing.Job;

var result = JobSequencing.jobSequencing(List.of(
        new Job("a", 2, 100), new Job("b", 1, 19), new Job("c", 2, 27), new Job("d", 1, 25), new Job("e", 3, 15)));
result.profit();   // 142
result.schedule(); // [c, a, e]
```
A deadline `< 1` or a profit `< 0` throws `IllegalArgumentException`; no jobs gives profit 0.

## Common mistakes
- Putting each job in the earliest free slot (loses profit; see the `latest free slot` case).
- Sorting by deadline instead of profit.
- A 0-based slot array, so a job with deadline 1 has nowhere to go.

## How to run
`JobSequencing` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.greedy.jobsequencing.JobSequencing
# or, without make:
mvn -q compile && java -cp target/classes algorithms.greedy.jobsequencing.JobSequencing
```

## Related lessons
- [activityselection](../activityselection/README.md): scheduling by finish time, no profits.
- [disjointset](../../../datastructures/disjointset/README.md): the speed-up for the slot search.
