# Radix sort, LSD base 10 (Rust)

`radix_sort` and `radix_sort_by_key` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_radixsort`.

```bash
cd dsa/rust
cargo run --example sorting_radixsort    # or: make run EXAMPLE=sorting_radixsort
```

## What it is

A non-comparison sort for integers: sort by the last decimal digit, then by the tens digit, then
the hundreds, and so on. Each pass is a **stable** distribution, so after the pass on digit `d`
the keys are ordered by their last `d + 1` digits. It beats O(n log n) when the number of digits
is small.

## How it works

1. Find `min` and `max` of the keys. **Shift** every key by the minimum, `key − min ≥ 0`, so
   negative numbers need no special digit rules (in Rust `-45 % 10 == -5`). Whole records move
   between passes, never the shifted numbers, so nothing is shifted back.
2. For `place = 1, 10, 100, …` while `place ≤ max − min` (at least one pass):
   distribute the current order by digit `(shifted / place) % 10` with a counting pass:
   count each digit, prefix-sum the counts into start positions, then place elements left to
   right (that keeps equal digits in their current order).
3. The implementation reorders a vector of input **indexes** and clones each record once at the
   end. Shifted keys are `u64` (any `max − min` of two `i64` fits), and `checked_mul` stops the
   place before it overflows.

The passes on plain digits (for readability this example ignores the shift; the real code
works on `key − 2` here, which changes the digits but not the idea):

```
[170, 45, 75, 90, 802, 24, 2, 66]
ones:      [170, 90, 802, 2, 24, 45, 75, 66]
tens:      [802, 2, 24, 45, 66, 170, 75, 90]
hundreds:  [2, 24, 45, 66, 75, 90, 170, 802]
```

## Complexity

| | |
|---|---|
| Time | O(d · (n + 10)), d = number of decimal digits of `max − min` (≤ 20 for `i64`) |
| Extra space | O(n) |
| Stable | yes |

## When to use it

Many integers (or fixed-width keys such as dates, IP addresses, fixed-length strings) with a
bounded number of digits. Production versions use base 256 or 2¹⁶ to need fewer passes. Not for
floating point or arbitrary comparisons, and not worth it for small n.

## Usage

```rust
use dsa::algorithms::sorting::radixsort::{radix_sort, radix_sort_by_key};

assert_eq!(radix_sort(&[170, -45, 75, -90, 802, 2]), vec![-90, -45, 2, 75, 170, 802]);
let records = [(45, "e"), (2, "a"), (45, "b")];
assert_eq!(radix_sort_by_key(&records, |r| r.0), vec![(2, "a"), (45, "e"), (45, "b")]);
```

## Common mistakes

* Taking digits of negative keys directly (different sign rules per language) instead of shifting
  by the minimum (named bug `radix_sort_handles_negative_numbers`).
* An unstable per-digit pass: the lower digits' order is lost and the result is wrong.
* Computing `max − min` in `i64` (overflows for extreme keys) or looping `place *= 10` past
  `u64::MAX`.

## Related lessons

[countingsort](../countingsort/README.md) (the per-digit idea on the whole key),
[bucketsort](../bucketsort/README.md), [mergesort](../mergesort/README.md) (stable comparison sort).
