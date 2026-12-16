# Binary search on the answer

## What it is
Binary search over the range of **possible answers** instead of over an array.
It works whenever a yes/no predicate on candidate answers is monotone
(no, no, ..., no, yes, yes, ... or the reverse).

```python
integer_sqrt(n: int) -> int   # floor(sqrt(n)), ValueError if n < 0
```

## How it works (integer square root)
1. The predicate `x * x <= n` is true for `x = 0` and false for `x = n + 1`, and
   it flips exactly once. The answer is the last `x` where it is true.
2. Keep `lo` (predicate true) and `hi` (predicate false): start with `lo = 0`, `hi = n + 1`.
3. While `hi - lo > 1`: test `mid = (lo + hi) // 2`; if `mid * mid <= n` move
   `lo = mid`, else `hi = mid`. The invariant `lo² <= n < hi²` holds throughout.
4. Return `lo`.

The same template answers "smallest capacity that ships all packages in D days",
"minimum time to finish all tasks" and many more: write the predicate, find the boundary.

## Complexity
O(log n) predicate evaluations, O(1) extra space. Exact for any size of `n`:
no floating point is involved.

## When to use it
* The answer is a number in a known range and you can cheaply check "is `x` big enough?".
* Floating-point `math.sqrt` would lose precision (above 2^53). In real code use `math.isqrt`.

## Usage
```python
from algorithms.searching.binarysearchonanswer import integer_sqrt

assert integer_sqrt(99) == 9
assert integer_sqrt(10**12) == 10**6
```

## Common mistakes
* A predicate that is not monotone: binary search then returns garbage.
* Mixing up "last true" and "first false" (off by one).
* `int(math.sqrt(n))` for large `n`: rounding error gives the wrong answer.
* An infinite loop from `lo = mid` when the loop condition is `lo < hi` instead of `hi - lo > 1`.
