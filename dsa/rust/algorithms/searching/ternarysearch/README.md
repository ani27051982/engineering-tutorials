# Ternary search (Rust)

`ternary_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `searching_ternarysearch`.

```bash
cd dsa/rust
cargo run --example searching_ternarysearch    # or: make run EXAMPLE=searching_ternarysearch
```

## What it is

Finds the maximum of a **strictly unimodal** sequence: strictly increasing, then strictly
decreasing (either part may be empty). Two probes split the range into thirds; comparing them
tells which outer third cannot hold the peak, and that third is discarded. The same idea finds the
extremum of a unimodal *function* over real numbers (projectile range, cost curves).

## How it works

Closed interval `[lo, hi] = [0, n − 1]`:

1. While `hi − lo > 2`: `m1 = lo + (hi − lo) / 3`, `m2 = hi − (hi − lo) / 3`.
   * `items[m1] < items[m2]`: `m1` is on the rising slope, the peak is after it: `lo = m1 + 1`.
   * otherwise: the peak is before `m2`: `hi = m2 − 1`. Equal probes can only happen with the
     peak strictly between them, so this is safe.
2. Scan the last ≤ 3 elements and return the first index of the largest.

```
[1, 3, 5, 7, 6, 2]: m1 = 1 (3), m2 = 4 (6) → 3 < 6 → lo = 2
range [2, 5] has 4 elements: m1 = 3 (7), m2 = 4 (6) → hi = 3
scan [2, 3] → index 3
```

**Plateaus** (equal neighbours) break the precondition: the result stays deterministic but may not
be the maximum. `[0, 0, 0, 0, 0, 0, 0, 9, 0]` returns 0 (probes 2 and 6 compare equal and the
peak is discarded). The function does not try to detect that.

## Complexity

| | |
|---|---|
| Time | O(log n): each step keeps two thirds (log base 3/2) |
| Extra space | O(1) |

## Errors

`Err(DsaError::Empty)` for an empty slice (no maximum exists).

## When to use it

Peaks of unimodal functions, especially continuous ones (stop when the interval is small enough).
On an *array*, binary search on the slope (`items[i] < items[i + 1]`) needs fewer comparisons;
ternary search is the classic way to teach the "discard the part that cannot contain it" idea.

## Usage

```rust
use dsa::algorithms::searching::ternarysearch::ternary_search;

assert_eq!(ternary_search(&[1, 3, 5, 7, 6, 2])?, 3);
assert_eq!(ternary_search(&[1, 2, 3])?, 2);           // only rising: peak at the end
assert!(ternary_search::<i32>(&[]).is_err());
```

## Common mistakes

* Moving `lo = m1` / `hi = m2` (without ±1) and looping forever on small ranges.
* Using it on data with plateaus and expecting the true maximum.
* Stopping the loop at `hi − lo > 1` and forgetting to compare the last candidates.

## Related lessons

[binarysearch](../binarysearch/README.md),
[binarysearchonanswer](../binarysearchonanswer/README.md).
