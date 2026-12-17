# Pair sum in a sorted array (Rust)

`pair_sum` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `twopointers_pairsum`.

```bash
cd dsa/rust
cargo run --example twopointers_pairsum    # or: make run EXAMPLE=twopointers_pairsum
```

## What it is

Find indices `i < j` with `sorted[i] + sorted[j] == target` in an ascending slice, or `None` (the
fixtures write a pair as `[i, j]` and "none" as `[]`). Checking every pair is O(n²); two pointers
do it in one pass.

## How it works

1. `i = 0`, `j = len − 1` (return `None` for an empty slice first).
2. While `i < j`, compare `sorted[i] + sorted[j]` (computed in `i128`) with the target:
   * equal: return `Some((i, j))`;
   * too small: only a larger left value can help, so `i += 1`;
   * too large: only a smaller right value can help, so `j −= 1`.
3. If the pointers meet, there is no pair.

Each move discards a value that cannot be part of any remaining pair, so nothing is missed. The
exact loop matters: it decides *which* pair is returned when several exist, and the fixtures
expect this one.

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(1) |

## When to use it

Sorted input and a pair condition that is monotonic in each pointer: two-sum on sorted data,
closest pair to a target, counting pairs below a target, and as the inner loop of 3-sum.

## Usage

```rust
use dsa::algorithms::twopointers::pairsum::pair_sum;

assert_eq!(pair_sum(&[1, 2, 4, 7, 11, 15], 15), Some((2, 4)));
assert_eq!(pair_sum(&[1, 2, 3], 7), None);
```

## Common mistakes

* Running it on unsorted input: the pointer moves are no longer safe.
* `while i <= j`, which pairs an element with itself.
* `len − 1` on an empty slice: `usize` underflow (panics in debug builds).
* Overflow in `a[i] + a[j]` for large values; this version widens to `i128`.
