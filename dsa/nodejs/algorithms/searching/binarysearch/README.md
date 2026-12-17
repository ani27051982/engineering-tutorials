# Binary search

Halve the search range of a **sorted** array at every step. Three functions:
`lowerBound` (first index with `xs[i] >= target`), `binarySearch` (the
**leftmost** index of the target, built on `lowerBound`) and `searchRotated`
(a sorted array of distinct values rotated at an unknown pivot).

File: [`binary-search.js`](binary-search.js) ·
API: `lowerBound(sorted, t)`, `binarySearch(sorted, t)`, `searchRotated(rotated, t)`

## How it works
`lowerBound` uses the half-open interval `[lo, hi)` with `lo = 0`, `hi = n`:
1. While `lo < hi`, look at `mid = (lo + hi) >>> 1`.
2. If `xs[mid] < t` the answer is right of `mid`: `lo = mid + 1`; otherwise `hi = mid`.
3. Invariant: everything left of `lo` is `< t`, everything from `hi` on is `>= t`. At the end `lo === hi` is the answer.

`binarySearch` returns `lowerBound` if that slot holds `t`, else `-1`.
`searchRotated` (closed interval) checks which half of `[lo..mid..hi]` is sorted and whether `t` lies in it.

## Complexity
| Function | Time | Space |
|---|---|---|
| `lowerBound`, `binarySearch`, `searchRotated` | O(log n) | O(1) |

## When to use it
- Membership or position queries on sorted data; `lowerBound` also gives the insertion
  point and "how many values are < t".
- Rotated sorted arrays (circular logs, rotated buffers): `searchRotated`.

## Usage
```js
import { binarySearch, lowerBound, searchRotated } from './binary-search.js';

binarySearch([1, 2, 2, 2, 3], 2);          // 1 (leftmost)
lowerBound([1, 3, 5, 7], 6);               // 3
searchRotated([4, 5, 6, 7, 0, 1, 2], 0);   // 4
```

## Common mistakes
- Mixing `[lo, hi]` and `[lo, hi)` conventions: infinite loops or skipped elements.
- Returning on the first `a[mid] === t`: with duplicates the index is arbitrary (named regression test).
- `(lo + hi) / 2` without flooring gives a fractional index in JavaScript.
- Running it on unsorted data: no error, just wrong answers.
- `searchRotated` with duplicates: `xs[lo] <= xs[mid]` no longer tells which half is sorted.

## How to run
`binary-search.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/searching/binarysearch/binary-search.js
```
