# Bucket sort (Rust)

`bucket_sort` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `sorting_bucketsort`.

```bash
cd dsa/rust
cargo run --example sorting_bucketsort    # or: make run EXAMPLE=sorting_bucketsort
```

## What it is

Divide the value range into `n` equal-width buckets, drop each value into its bucket, sort each
bucket (they are small when the data is spread evenly) and concatenate. On uniformly distributed
values that is linear time.

## How it works

1. `n = len(items)` buckets; find `min` and `max`.
2. Value `x` goes to bucket `(x − min) · n / (max − min + 1)` (integer division). The `+ 1` keeps
   the maximum in bucket `n − 1`; the product is computed in `i128`, because `(x − min) · n`
   passes 32 bits even for modest inputs.
3. Values are distributed in input order, each bucket is sorted with the stable
   [insertion sort](../insertionsort/README.md) lesson, and the buckets are concatenated.

```
[10, 0, 10, 5], n = 4, width = 11
10 → 10·4/11 = 3,  0 → 0,  5 → 20/11 = 1
buckets: [0] [5] [] [10, 10]  →  [0, 5, 10, 10]
```

## Complexity

| | |
|---|---|
| Time | O(n) expected on uniform data; O(n²) when everything lands in one bucket |
| Extra space | O(n) for the buckets |
| Stable | yes, as implemented (input-order distribution + stable insertion sort) |

## When to use it

Values known to be spread fairly evenly over a range (sensor readings, hashes, uniform random
numbers). Skewed data (most values in one bucket) degrades to insertion sort's O(n²).

## Usage

```rust
use dsa::algorithms::sorting::bucketsort::bucket_sort;

assert_eq!(bucket_sort(&[10, 0, 10, 5]), vec![0, 5, 10, 10]);
assert_eq!(bucket_sort(&[1_000_000_000, -1_000_000_000, 0]), vec![-1_000_000_000, 0, 1_000_000_000]);
```

## Common mistakes

* Dividing by `max − min` instead of `max − min + 1`: the maximum's index is `n`, out of range
  (named bug `bucket_sort_maximum_lands_in_bucket_n_minus_one`), and all-equal input divides by
  zero.
* Doing the index arithmetic in 32 bits.
* Using an unstable sort inside the buckets when stability matters.

## Related lessons

[insertionsort](../insertionsort/README.md) (sorts each bucket),
[countingsort](../countingsort/README.md) (one bucket per value), [radixsort](../radixsort/README.md).
