# Job sequencing with deadlines (Rust)

`job_sequencing` in [`mod.rs`](mod.rs), returning a `JobSchedule { profit, count, schedule }`.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `greedy_jobsequencing`.

```bash
cd dsa/rust
cargo run --example greedy_jobsequencing    # or: make run EXAMPLE=greedy_jobsequencing
```

## What it is

Each job `(id, deadline, profit)` takes one unit of time and pays its profit only if it is done by
its deadline. Time is divided into slots 1, 2, 3, …; slot `t` may hold a job whose deadline is
`>= t`. Choose and place jobs to maximise the total profit.

## How it works

1. Order the jobs by profit, highest first (ties: input order).
2. Put each job in the **latest** free slot `t <= deadline`; if none is free, skip the job.
3. The schedule is the ids of the filled slots in slot order.

Using the latest free slot keeps early slots open for jobs with tighter deadlines. The slots here
are a `BTreeMap` of occupied slot → job, so a deadline of 10⁹ needs no 10⁹-element array: finding
the latest free slot walks down past at most n occupied slots.

## Complexity

| | |
|---|---|
| Time | O(n log n) sort + O(n² log n) worst case for the slot search (the classic array version is O(n · max deadline); a disjoint-set "next free slot" makes it nearly O(n log n)) |
| Space | O(n) |

## When to use it

Unit-time tasks with deadlines on one machine: scheduling ads in time slots, batch jobs before a
cut-off. Not when jobs have different lengths (that is weighted interval scheduling or a
knapsack-like DP), nor with several machines.

## Usage

```rust
use dsa::algorithms::greedy::jobsequencing::job_sequencing;

let jobs = [("a", 2, 100), ("b", 1, 19), ("c", 2, 27), ("d", 1, 25), ("e", 3, 15)];
let plan = job_sequencing(&jobs)?;
assert_eq!((plan.profit, plan.count), (142, 3));
assert_eq!(plan.schedule, ["c", "a", "e"]);
```

## Common mistakes

* Placing a job in the earliest free slot: `a(2, 100)` in slot 1 leaves `b(1, 50)` nowhere.
* Sorting by deadline instead of profit.
* A 0-based slot array, so deadline 1 maps nowhere.
* Allocating `max deadline` slots when deadlines can be huge.

## Related lessons

[activityselection](../activityselection/README.md),
[disjointset](../../../datastructures/disjointset/README.md) (the fast slot search).
