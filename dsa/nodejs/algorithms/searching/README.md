# Searching

File: [`searching.js`](searching.js)

| Function | Input | Time | Returns |
|---|---|---|---|
| `linearSearch(xs, t)` | any array | O(n) | first index or `-1` |
| `lowerBound(sorted, t)` | sorted | O(log n) | first index with `xs[i] >= t` (`length` if none) |
| `binarySearch(sorted, t)` | sorted | O(log n) | **leftmost** index of `t` or `-1` |
| `searchRotated(rotated, t)` | sorted distinct values, rotated | O(log n) | index or `-1` |
| `integerSqrt(n)` | non-negative safe integer | O(log n) | `floor(sqrt(n))` |

All use O(1) extra space.

## When to use it
- Unsorted or tiny data: linear search.
- Sorted data: binary search. `lowerBound` also gives the insertion point and
  answers "how many values are < t?".
- "Binary search on the answer" (`integerSqrt`): whenever a yes/no predicate flips
  exactly once over a range (minimum capacity, smallest feasible speed...).

## The one convention
Every search on a plain sorted array uses the half-open interval `[lo, hi)` and
`while (lo < hi)`. Invariant: everything left of `lo` is `< t`, everything from
`hi` on is `>= t`. When the loop ends `lo === hi` is the answer.

## Usage

```js
import { binarySearch, lowerBound, searchRotated, integerSqrt } from './searching.js';

binarySearch([1, 2, 2, 2, 3], 2);       // 1 (leftmost)
lowerBound([1, 3, 5, 7], 6);            // 3
searchRotated([4, 5, 6, 7, 0, 1, 2], 0); // 4
integerSqrt(17);                        // 4
```

## Common mistakes
- Mixing `[lo, hi]` and `[lo, hi)` conventions: infinite loops or skipped elements.
- Returning on the first `a[mid] === t`: with duplicates the index is arbitrary.
- `(lo + hi) / 2` without flooring gives a fractional index in JavaScript.
- Binary search on unsorted data silently returns wrong answers.
