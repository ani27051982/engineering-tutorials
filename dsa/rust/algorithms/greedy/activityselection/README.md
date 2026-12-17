# Activity selection (Rust)

`activity_selection` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `greedy_activityselection`.

```bash
cd dsa/rust
cargo run --example greedy_activityselection    # or: make run EXAMPLE=greedy_activityselection
```

## What it is

Given activities as `(start, finish)` pairs, choose as many as possible that do not overlap. Two
activities are compatible when the later one starts at or after the earlier one finishes
(touching is fine). The result is the list of **original indices** in pick order.

## How it works

1. Sort the indices by `(finish, start, index)`: earliest finish first; start and index only make
   the answer unique when finishes tie.
2. Take the first activity. Then walk the sorted list and take every activity whose start is
   `>=` the finish of the last one taken.

**Why it is optimal.** Some optimal schedule begins with the activity that finishes first: replace
that schedule's first activity with it, and nothing new overlaps because it ends no later. What is
left is the same problem on the activities starting after it, so the argument repeats.

## Complexity

| | |
|---|---|
| Time | O(n log n) for the sort, then O(n) |
| Extra space | O(n) for the sorted index list |

## When to use it

Booking one room, one machine or one person for as many requests as possible. Not when activities
have **weights** (maximise total value): that is weighted interval scheduling, a DP. Not for using
the fewest rooms for all activities: that is interval partitioning (sort by start, min-heap of
finish times).

## Usage

```rust
use dsa::algorithms::greedy::activityselection::activity_selection;

let picked = activity_selection(&[(1, 4), (3, 5), (0, 6), (5, 7), (8, 9)])?;
assert_eq!(picked, vec![0, 3, 4]);
assert!(activity_selection(&[(4, 2)]).is_err()); // start after finish
```

## Common mistakes

* Sorting by start time or by duration: both have counter-examples.
* Strict `>`: touching activities (`[1,2]`, `[2,3]`) wrongly become incompatible.
* Returning positions in the sorted order instead of the original indices.
* Breaking finish-time ties inconsistently, so different runs (or languages) disagree.

## Related lessons

[jobsequencing](../jobsequencing/README.md), [fractionalknapsack](../fractionalknapsack/README.md),
[mergesort](../../sorting/mergesort/README.md).
