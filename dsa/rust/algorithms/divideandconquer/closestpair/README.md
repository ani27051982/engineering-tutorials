# Closest pair of points (Rust)

`closest_pair` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `divideandconquer_closestpair`.

```bash
cd dsa/rust
cargo run --example divideandconquer_closestpair    # or: make run EXAMPLE=divideandconquer_closestpair
```

## What it is

Given at least two points `(x, y)` with integer coordinates, the **squared** distance between the
closest two. Squared distances of integer points are exact integers, so no square root and no
floating point are needed; duplicate points give 0.

## How it works

1. Sort the points by x (then y).
2. `solve(points)`: with 3 or fewer points, compare every pair. Otherwise split at the middle
   index, solve both halves, and let `best` be the smaller answer.
3. A closer pair must straddle the split line `x = mid_x`, so both points are in the **strip**
   `(x − mid_x)² < best`. Walk the strip in y order and compare each point only with the next
   ones while `(dy)² < best`: a packing argument shows that is at most 7 comparisons per point.
4. The y order costs nothing extra: each call returns its points **merged by y**, exactly like
   merge sort, so the strip is just a filter.

## Complexity

| | |
|---|---|
| Time | O(n log n) (`T(n) = 2T(n/2) + O(n)`) |
| Extra space | O(n); recursion depth ⌈log₂ n⌉ |

Coordinates are `i64` and arithmetic is done in `i128`: exact while every |coordinate| is below
2⁶²; beyond that a squared distance saturates at `i128::MAX` instead of panicking.

## When to use it

Collision detection, clustering seeds, geographic "nearest two" queries, and as the classic
geometric divide-and-conquer example. For many nearest-neighbour queries build a k-d tree or a
grid; in practice, randomized grid hashing is also expected O(n).

## Usage

```rust
use dsa::algorithms::divideandconquer::closestpair::closest_pair;

assert_eq!(closest_pair(&[(0, 0), (3, 4), (10, 10)])?, 25); // distance 5, squared
assert_eq!(closest_pair(&[(1, 1), (1, 1)])?, 0);
assert!(closest_pair(&[(1, 2)]).is_err()); // fewer than two points
```

## Common mistakes

* Returning the root as a float (inexact, and not the contract).
* Ignoring pairs that straddle the split (`pair straddles the split` case expects 1).
* Using `<=` in the strip bounds, which does extra work, or comparing x instead of y inside the strip.
* Re-sorting the strip at every level, which makes it O(n log² n).

## Related lessons

[mergesort (inversions)](../mergesort/README.md), [mergesort (sorting)](../../sorting/mergesort/README.md).
