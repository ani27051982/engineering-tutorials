# Binary search on the answer (R)

File: [`integer_sqrt.R`](integer_sqrt.R) · function `integer_sqrt(n)`

## What it is
Binary search does not need an array. If a yes/no question about a
candidate answer is "yes, yes, ..., yes, no, no, ..." as the candidate
grows, binary search finds the last "yes" in O(log range) steps. The worked
example is the integer square root: the largest `r` with `r * r <= n`.

## How it works
1. The answer lies in `[lo, hi] = [0, n]`. Invariant: `lo * lo <= n`, and
   every `r > hi` has `r * r > n`.
2. While `lo < hi`: take `mid = lo + (hi - lo + 1) %/% 2` (rounded UP).
3. If `mid * mid <= n` the answer is at least `mid`: `lo = mid`;
   otherwise it is below `mid`: `hi = mid - 1`.
4. When the window has one value, that is the answer.

## Complexity
O(log n) time, O(1) space.

## When to use it
Whenever you can test a candidate answer cheaply and the test is monotone:
"smallest capacity that ships all packages in D days", "largest minimum
distance", square and k-th roots, scheduling with a deadline.

## API
`integer_sqrt(n)`: `floor(sqrt(n))` for a non-negative whole number;
otherwise `tutorial_value_error`.

## Usage
```r
source("load_all.R")
integer_sqrt(17)     # 4
integer_sqrt(2^40)   # 1048576
```

## Common mistakes
* Rounding `mid` down while setting `lo <- mid`: the window stops shrinking
  when `hi = lo + 1` and the loop never ends.
* A predicate that is not monotone: binary search then returns nonsense.
* Using `sqrt()` and `floor()` on huge numbers, where floating-point
  rounding can be off by one; the search is exact.
