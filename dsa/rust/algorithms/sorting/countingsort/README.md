# Counting sort (Rust)

`counting_sort` and `COUNTING_SORT_MAX_RANGE` in [`mod.rs`](mod.rs).

## What it is

A sort for integers that never compares two elements: it counts how many times each value occurs
and writes the values back out in increasing order. That beats the O(n log n) lower bound for
comparison sorts when the value range is small.

## How it works

1. Find `min` and `max`; the range is `k = max − min + 1` (computed in `i128`, since
   `max − min` can overflow `i64`).
2. If `k` exceeds `COUNTING_SORT_MAX_RANGE` (2²⁴), return `Err(DsaError::RangeTooLarge)` rather
   than allocating a huge table.
3. `counts[value − min] += 1` for every value.
4. Walk `counts` in order and emit `min + offset` `counts[offset]` times.

## Complexity

| | |
|---|---|
| Time | O(n + k) |
| Extra space | O(k) for the count table |
| Stable | yes (the classic prefix-sum version keeps records in order; this one sorts plain integers) |

## When to use it

Integers (or keys mapped to integers) in a small known range: ages, exam scores, bytes, ratings.
It is also the per-digit step inside radix sort. With a wide range (`k ≫ n`) the table dominates
and a comparison sort is better.

## Usage

```rust
use dsa::algorithms::sorting::countingsort::counting_sort;

assert_eq!(counting_sort(&[4, -2, 2, 8, 3, 3, 1])?, vec![-2, 1, 2, 3, 3, 4, 8]);
assert!(counting_sort(&[0, 1 << 40]).is_err()); // range too large
```

## Common mistakes

* Assuming values start at 0: negative numbers need the `− min` offset.
* Computing `max − min` in the input type, which overflows for extreme values.
* Allocating the table without a size check: one outlier can request gigabytes.
