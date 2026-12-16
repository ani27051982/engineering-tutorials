# Binary search on the answer (Rust)

`integer_sqrt` in [`mod.rs`](mod.rs). More worked examples are coming.

## What it is

Binary search does not need an array. It needs a yes/no question `ok(x)` that is true for every
`x` up to some point and false after it (monotonic). Then the boundary, which is often the answer
to an optimisation problem, can be found by binary search over the range of possible answers.

`integer_sqrt(n)` asks "is `r * r <= n`?". That is true for `r = 0, 1, …, ⌊√n⌋` and false
afterwards, so the largest `r` that says yes is the integer square root.

## How it works

1. Pick bounds with `ok(lo)` true and `ok(hi)` false: here `lo = 0`, `hi = 2³²` (the root of any
   `u64` is below 2³²).
2. While `hi − lo > 1`: `mid = lo + (hi − lo) / 2`; if `ok(mid)` set `lo = mid`, else `hi = mid`.
3. The invariant `ok(lo) && !ok(hi)` holds throughout, so when they are adjacent, `lo` is the
   answer.

`mid * mid` is computed in `u128` so it cannot overflow.

## Complexity

| | |
|---|---|
| Time | O(log(range)) evaluations of `ok`: 32 steps for a `u64` square root |
| Extra space | O(1) |

## When to use it

"Find the smallest/largest value such that …" problems where checking a candidate is easy:
minimum ship capacity to deliver within D days, smallest maximum page load when splitting books,
earliest time a condition becomes true, integer roots.

## Usage

```rust
use dsa::algorithms::searching::binarysearchonanswer::integer_sqrt;

assert_eq!(integer_sqrt(15), 3);
assert_eq!(integer_sqrt(16), 4);
assert_eq!(integer_sqrt(u64::MAX), 4_294_967_295);
```

## Common mistakes

* A predicate that is not monotonic: binary search then returns an arbitrary boundary.
* Bounds that do not satisfy the invariant (for example `hi` that is itself a valid answer).
* Overflow when evaluating the predicate (`mid * mid` in `u64`).
* Using floating point `sqrt` and truncating: wrong for large `u64` values near perfect squares.
