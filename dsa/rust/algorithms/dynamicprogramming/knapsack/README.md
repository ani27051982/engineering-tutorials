# 0/1 knapsack (Rust)

`knapsack` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_knapsack`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_knapsack    # or: make run EXAMPLE=dynamicprogramming_knapsack
```

## What it is

Each item has a weight and a value. Choose a subset with total weight at most `capacity` and the
largest total value, taking each item **at most once** (0 or 1 of it, hence the name). Trying all
2ⁿ subsets is hopeless for large n; DP over capacities is pseudo-polynomial.

## How it works

1. `best[c]` = best value achievable with capacity `c` using the items seen so far; initially all
   0 (no items).
2. For each item `(w, v)`, for `c` from `capacity` **down** to `w`:
   `best[c] = max(best[c], best[c − w] + v)` ("skip it" vs "take it").
3. Answer: `best[capacity]`.

Going downwards means `best[c − w]` still describes the items *before* this one, so the item is
counted at most once. Going upwards would let it be reused: that is the unbounded knapsack.

## Complexity

| | |
|---|---|
| Time | O(items × capacity) |
| Extra space | O(capacity) (one row instead of the full items × capacity table) |

## When to use it

Budget allocation, choosing tasks within a time limit, cargo loading, subset sum (values = weights).
If items can be split, the greedy fractional knapsack is optimal instead.

## Usage

```rust
use dsa::algorithms::dynamicprogramming::knapsack::knapsack;

assert_eq!(knapsack(&[10, 20, 30], &[60, 100, 120], 50)?, 220);
assert_eq!(knapsack(&[1, 1], &[2_000_000_000, 2_000_000_000], 2)?, 4_000_000_000);
assert!(knapsack(&[1, 2], &[1], 5).is_err()); // LengthMismatch
```

## Common mistakes

* Looping capacities upwards (guarded by `knapsack_counts_each_item_once`).
* Greedy by value/weight ratio: optimal only for the fractional version.
* Adding values in 32 bits, or with a plain `+`: in a release build an overflow wraps, the wrapped
  total loses the `max`, and a smaller total comes back as if it were the answer (a debug build
  panics). Totals here are `u64` and use `checked_add`; one that does not fit is
  `DsaError::Overflow`.
* Forgetting it is pseudo-polynomial: a capacity of 10⁹ needs a 10⁹-entry table.
* Mismatched `weights`/`values` lengths silently truncated by `zip`; this version returns
  `DsaError::LengthMismatch`.
