# Binary search on the answer (Rust)

`integer_sqrt`, `ship_within_days`, `min_eating_speed` and `AnswerSearchError` in
[`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `searching_binarysearchonanswer`.

```bash
cd dsa/rust
cargo run --example searching_binarysearchonanswer    # or: make run EXAMPLE=searching_binarysearchonanswer
```

## What it is

Binary search does not need an array. It needs a yes/no question `ok(x)` that flips exactly once
as `x` grows (monotonic). Then the boundary, which is often the answer to an optimisation
problem, can be found by binary search over the range of possible answers. Three worked examples:

* `integer_sqrt(n)` asks "is `r * r <= n`?": true for `r = 0, 1, …, ⌊√n⌋`, false afterwards. The
  largest yes is the integer square root.
* `ship_within_days(weights, days)`: packages must ship **in order**; each day loads a contiguous
  run whose total is at most the ship's capacity. "Can capacity `c` do it in `days` days?" is no,
  no, …, yes, yes as `c` grows. The first yes is the answer.
* `min_eating_speed(piles, h)` ("Koko eating bananas"): at speed `k` a pile of `p` takes
  `ceil(p / k)` hours. "Is the total ≤ `h`?" is no, …, yes as `k` grows. The first yes wins.

## How it works

The template (`first_feasible` in the code):

1. Pick a range `[lo, hi]` that surely holds the answer, with `ok(hi)` true.
   * ship: `[max(weights), sum(weights)]`: below the heaviest package that package never fits;
     the total ships everything in one day.
   * Koko: `[1, max(piles)]`: at the largest pile's size every pile takes one hour.
2. While `lo < hi`: `mid = lo + (hi − lo) / 2`; if `ok(mid)` then `hi = mid` (mid works, maybe
   something smaller does too) else `lo = mid + 1` (mid fails, so does everything below).
3. `lo` is the first value that works.

The checks are greedy linear passes: start a new day when the next package does not fit
(`w > capacity − load`, which cannot overflow); add `p / k` plus one if there is a remainder (an
integer ceiling, exact for any size). `integer_sqrt` uses the "last yes" variant with
`ok(lo) && !ok(hi)` and computes `mid * mid` in `u128`.

## Complexity

| Function | Time | Extra space |
|---|---|---|
| `integer_sqrt` | O(log n): 32 steps for a `u64` | O(1) |
| `ship_within_days` | O(n log(sum)) | O(1) |
| `min_eating_speed` | O(n log(max pile)) | O(1) |

## Errors

Inputs are `u64`, so negative sizes cannot be passed at all. `ship_within_days` and
`min_eating_speed` return `AnswerSearchError::Empty` for no packages/piles, `ZeroSize { index }`
for a 0, and `NotEnoughTime { needed, available }` for `days == 0` or `h < piles.len()` (each pile
needs at least an hour, so no speed is enough).

## When to use it

"Find the smallest/largest value such that …" problems where checking one candidate is easy:
minimum capacity or speed, smallest maximum load when splitting work, earliest day a condition
becomes true, integer roots. The signal: the answer is a number in a known range, and "is `x`
enough?" only gets easier as `x` grows.

## Usage

```rust
use dsa::algorithms::searching::binarysearchonanswer::{integer_sqrt, min_eating_speed, ship_within_days};

assert_eq!(integer_sqrt(15), 3);
assert_eq!(integer_sqrt(u64::MAX), 4_294_967_295);
assert_eq!(ship_within_days(&[1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 5), Ok(15));
assert_eq!(min_eating_speed(&[3, 6, 7, 11], 8), Ok(4));
assert!(min_eating_speed(&[3, 3], 1).is_err()); // two piles need two hours
```

## Common mistakes

* A predicate that is not monotonic: binary search then returns an arbitrary boundary.
* Starting the ship search at 1 instead of `max(weights)`: the greedy check never fails, it just
  opens more days, and returns a capacity that cannot lift the heaviest package (named bug
  `ship_capacity_lower_bound_is_the_heaviest_package`).
* `(p as f64 / k as f64).ceil()`: wrong for piles above 2⁵³ (named bug
  `koko_uses_an_integer_ceiling_on_huge_piles`).
* Overflow when evaluating the predicate (`mid * mid` in `u64`, `load + w`).
* Using floating point `sqrt` and truncating: wrong for large `u64` values near perfect squares.

## Related lessons

[binarysearch](../binarysearch/README.md) (the same loop over an array),
[ternarysearch](../ternarysearch/README.md).
