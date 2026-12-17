# Fractional knapsack (Rust)

`fractional_knapsack` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `greedy_fractionalknapsack`.

```bash
cd dsa/rust
cargo run --example greedy_fractionalknapsack    # or: make run EXAMPLE=greedy_fractionalknapsack
```

## What it is

Items have a weight and a value; the knapsack holds `capacity` units of weight. Unlike the 0/1
knapsack, **any fraction** of an item may be taken (think gold dust, not gold bars), and then a
greedy choice is optimal.

## How it works

1. Order the items by value per unit of weight, `value / weight`, highest first. Ratios are
   compared by cross-multiplication, `v_i · w_j` vs `v_j · w_i` in `i128`, so floats never decide
   the order. Ties keep input order (the total does not depend on it).
2. Walk the items: take `min(weight, room)` of each, worth `value · take / weight` (computed in
   `f64`), and subtract it from the room; stop when the knapsack is full.

**Why it is optimal.** Every unit of capacity is interchangeable; filling it with the best value
per unit available can only help. With indivisible items the last one may not fit, which is why
the 0/1 version needs DP.

## Complexity

| | |
|---|---|
| Time | O(n log n) (the sort) |
| Extra space | O(n) for the sorted index list |

## When to use it

Divisible resources: allocating bandwidth, budget, raw materials, or a time budget across tasks
that can be partly done. It also gives an upper bound used to prune branch-and-bound searches for
the 0/1 knapsack.

## Usage

```rust
use dsa::algorithms::greedy::fractionalknapsack::fractional_knapsack;

let best = fractional_knapsack(&[10, 20, 30], &[60, 100, 120], 50)?;
assert!((best - 240.0).abs() < 1e-9);
assert!(fractional_knapsack(&[0], &[5], 3).is_err()); // weight must be positive
```

## Common mistakes

* Integer division for the partial item: `10 · 1 / 3` must be `3.333…`, not 3.
* Sorting by value or by weight instead of by ratio.
* Comparing ratios as floats, which can misorder items whose ratios are nearly equal.
* Accepting zero weights (undefined ratio) or negative values/capacity; all are errors here.

## Related lessons

[knapsack](../../dynamicprogramming/knapsack/README.md) (the 0/1 version, DP),
[activityselection](../activityselection/README.md).
