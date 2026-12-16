# Binary search on the answer

Instead of searching an array, binary search over the **range of possible
answers**, using a yes/no predicate that flips exactly once (false ... false
true ... true, or the reverse). Worked example: the integer square root.

File: [`integer-sqrt.js`](integer-sqrt.js) · API: `integerSqrt(n)` → `floor(sqrt(n))`

## How it works (integerSqrt)
1. The predicate `k * k <= n` is true for small k and false for large k.
2. Search the first k in `[0, hi)` for which it is false, with the same `lo < hi`
   loop as `lowerBound`; the answer is that k minus 1.
3. `hi` is capped at `floor(sqrt(2^53 - 1)) + 2` so every `mid * mid` stays an exact integer.

## Complexity
Time O(log n) predicate evaluations, space O(1).

## When to use it
- "Find the smallest x such that ..." or "the largest x such that ..." when the
  predicate is monotonic: minimum ship capacity, smallest feasible speed, maximum minimum distance.
- When the answer is a number in a known range but there is no array to search.

## Usage
```js
import { integerSqrt } from './integer-sqrt.js';

integerSqrt(17);                        // 4
integerSqrt(Number.MAX_SAFE_INTEGER);   // 94906265
integerSqrt(-1);                        // throws RangeError
```

## Common mistakes
- A predicate that is not monotonic: binary search silently returns garbage.
- `Math.floor(Math.sqrt(n))` looks equivalent but can be off by one for large `n`
  because of floating-point rounding.
- Letting `mid * mid` exceed 2^53: the comparison becomes inexact.
- Off-by-one between "first true" and "last true"; decide which one you search for first.
