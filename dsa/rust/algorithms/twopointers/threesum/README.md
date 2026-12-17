# Three sum (Rust)

`three_sum` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `twopointers_threesum`.

```bash
cd dsa/rust
cargo run --example twopointers_threesum    # or: make run EXAMPLE=twopointers_threesum
```

## What it is

Find every **distinct triplet of values** `[a, b, c]`, taken from three different positions, with
`a + b + c == target`. Each triplet is sorted (`a <= b <= c`) and the list is sorted
lexicographically with no repeats: `[-1, 0, 1, 2, -1, -4]` with target 0 gives
`[[-1, -1, 2], [-1, 0, 1]]`.

## How it works

1. Sort a copy of the input.
2. Fix the first value `a[i]`. Skip `i` when `a[i] == a[i−1]`: every triplet starting with that
   value was already found.
3. Find pairs in `a[i+1..]` summing to `target − a[i]` with two pointers: `lo = i + 1`,
   `hi = n − 1`; too small → `lo += 1`, too big → `hi −= 1` (the [pair sum](../pairsum/README.md)
   walk).
4. On a hit record `[a[i], a[lo], a[hi]]`, move `lo` past every copy of `a[lo]`, and `hi −= 1`.

Sums are computed in `i128`, so extreme `i64` inputs cannot overflow.

## Complexity

| | |
|---|---|
| Time | O(n²) (sort O(n log n) + n two-pointer scans of O(n)) |
| Extra space | O(n) for the sorted copy, plus the output |

## When to use it

Any "k numbers that sum to X" question (3-sum, closest 3-sum, 4-sum by adding one more loop), and
as the standard example of reducing a dimension with sorting + two pointers. A hash set also gives
O(n²) but makes de-duplication messier.

## Usage

```rust
use dsa::algorithms::twopointers::threesum::three_sum;

assert_eq!(three_sum(&[-1, 0, 1, 2, -1, -4], 0), vec![[-1, -1, 2], [-1, 0, 1]]);
assert_eq!(three_sum(&[0, 0, 0, 0], 0), vec![[0, 0, 0]]);
assert!(three_sum(&[1, 2], 3).is_empty());
```

## Common mistakes

* Not skipping repeated values for `i` and `lo`: duplicate triplets (`many duplicates` case).
* Hard-coding the target to 0.
* Skipping duplicates of `i` by looking *ahead* (`a[i] == a[i+1]`), which loses triplets like
  `[-1, -1, 2]`.
* Overflow of `a + b + c` with large values (this version sums in `i128`).

## Related lessons

[pairsum](../pairsum/README.md), [removeduplicates](../removeduplicates/README.md),
[sorting](../../sorting/README.md).
