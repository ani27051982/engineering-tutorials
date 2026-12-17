# Job sequencing with deadlines

Each job takes one unit of time, has a deadline and a profit, and earns its profit only if it
finishes by its deadline. One machine. Choose and order jobs to maximise the total profit.

File: [`job-sequencing.js`](job-sequencing.js) ·
API: `jobSequencing(jobs)` with `jobs = [[id, deadline, profit], ...]` →
`{ profit, count, schedule }`

## How it works
1. Sort the jobs by profit, highest first (ties: input order).
2. Slots are numbered `1 .. maxDeadline`; slot `t` covers time `(t-1, t]`.
3. For each job, scan from slot `deadline` down to 1 and put it in the first free slot,
   i.e. the **latest** free slot it can use. If none is free, skip the job.
4. `schedule` lists the filled slots' job ids in slot order.

Example: `a(2,100) b(1,19) c(2,27) d(1,25) e(3,15)` → `a` takes slot 2, `c` slot 1, `b` and
`d` find nothing, `e` slot 3 → schedule `[c, a, e]`, profit 142.

Why "latest slot": a job placed as late as possible leaves the early slots for jobs whose
deadlines are tighter. Placing `a` in slot 1 would lock out `c`.

## Complexity
| version | time | space |
|---|---|---|
| backwards slot scan (this lesson) | O(n log n + n·D) | O(n + D) |
| union-find "next free slot" | O(n log n + n α(n)) | O(n + D) |

`D` is the largest deadline.

## When to use it
- Unit-length tasks with hard deadlines and rewards: ad slots, batch jobs, exam questions.
- Not when jobs have different lengths (that becomes NP-hard knapsack-like scheduling).

## Usage
```js
import { jobSequencing } from './job-sequencing.js';

jobSequencing([['a', 2, 100], ['b', 1, 19], ['c', 2, 27], ['d', 1, 25], ['e', 3, 15]]);
// { profit: 142, count: 3, schedule: ['c', 'a', 'e'] }
jobSequencing([]);   // { profit: 0, count: 0, schedule: [] }
```

## Common mistakes
- Putting a job in the *earliest* free slot: it blocks later jobs with tighter deadlines.
- Sorting by deadline instead of by profit.
- Using 0-based slots so that a deadline-1 job has nowhere to go.

## How to run
`job-sequencing.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/greedy/jobsequencing/job-sequencing.js
```

## Related lessons
[activityselection](../activityselection/README.md),
[disjointset](../../../datastructures/disjointset/README.md) (the union-find speed-up).
