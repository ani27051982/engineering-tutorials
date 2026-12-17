# Interpolation search (Rust)

`interpolation_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `searching_interpolationsearch`.

```bash
cd dsa/rust
cargo run --example searching_interpolationsearch    # or: make run EXAMPLE=searching_interpolationsearch
```

## What it is

Binary search always probes the middle. Interpolation search probes where the target *should* be
if the values were spread evenly, the way you open a dictionary near the back for "zebra". On
uniformly distributed integers that needs only O(log log n) probes; on skewed data it can degrade
to a linear scan.

## How it works

Closed interval `[lo, hi]`, starting at `[0, n − 1]`:

1. Loop while `lo <= hi` and `items[lo] <= target <= items[hi]` (otherwise the target is outside
   the range and absent).
2. If `items[lo] == items[hi]`, the whole range equals the target: probe `pos = lo`. This also
   avoids dividing by zero.
3. Otherwise `pos = lo + (target − items[lo]) · (hi − lo) / (items[hi] − items[lo])`. Numerator
   ≥ 0 and denominator > 0, so integer division floors and `pos` lands in `[lo, hi]`. The product
   is computed in `i128`: `(target − items[lo]) · (hi − lo)` overflows 64 bits for wide values.
4. On a hit, step left over equal neighbours and return the leftmost copy. If `items[pos]` is
   smaller, `lo = pos + 1`; if larger, `hi = pos − 1`.

```
items = [0, 3, 6, …, 297] (100 values), target 150
pos = 0 + 150 · 99 / 297 = 50 → items[50] = 150, found in one probe
```

## Complexity

| | |
|---|---|
| Time | O(log log n) expected on uniform data; O(n) worst (e.g. powers of two) |
| Extra space | O(1) |

## When to use it

Large sorted arrays of numeric keys that are close to uniformly spread (IDs, timestamps at a
steady rate), especially when each probe is expensive (disk). For unknown distributions binary
search is the safe choice. It only works on keys you can subtract and divide, so this version
takes `&[i64]`.

## Usage

```rust
use dsa::algorithms::searching::interpolationsearch::interpolation_search;

let items: Vec<i64> = (0..100).map(|x| x * 3).collect();
assert_eq!(interpolation_search(&items, 297), Some(99));
assert_eq!(interpolation_search(&items, 100), None);
assert_eq!(interpolation_search(&[7, 7, 7], 7), Some(0)); // leftmost, no division by zero
```

## Common mistakes

* Dividing by `items[hi] − items[lo]` when it is 0 (all-equal range): a panic (named bug
  `interpolation_search_all_equal_divides_by_zero`).
* Computing the probe in 32 or 64 bits: the product overflows and `pos` leaves the range.
* Forgetting the range check `items[lo] <= target <= items[hi]`: the probe can land outside
  `[lo, hi]`.
* Returning the first hit instead of stepping left to the leftmost duplicate.

## Related lessons

[binarysearch](../binarysearch/README.md), [jumpsearch](../jumpsearch/README.md),
[exponentialsearch](../exponentialsearch/README.md).
