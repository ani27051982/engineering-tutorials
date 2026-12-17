# Ternary search

Find the peak of a **unimodal** array (strictly up, then strictly down) by
comparing two interior points and throwing away the third of the range that
cannot contain the peak.

File: [`ternary-search.js`](ternary-search.js) · API: `ternarySearch(unimodal)` → index of the maximum

## How it works
1. `lo = 0, hi = n - 1` (empty array → `RangeError`).
2. While more than three elements remain (`hi - lo > 2`):
   `m1 = lo + (hi - lo) / 3`, `m2 = hi - (hi - lo) / 3` (integer division).
   - `a[m1] < a[m2]`: m1 is on the rising slope, the peak is to its right → `lo = m1 + 1`;
   - otherwise m2 is on the falling slope (if they are equal, the peak is strictly between them)
     → `hi = m2 - 1`.
3. Scan the remaining `<= 3` elements; return the first index of the largest.

```
[1, 3, 5, 7, 6, 2]: lo 0, hi 5, m1 1 (3), m2 4 (6): 3 < 6 → lo 2
lo 2, hi 5: hi - lo = 3 > 2, m1 3 (7), m2 4 (6): 7 >= 6 → hi 3
scan [5, 7] → index 3
```

## Complexity
| Time | Space |
|---|---|
| O(log n) (about log base 1.5 of n iterations, 2 comparisons each) | O(1) |

## When to use it
- Maximising (or minimising) a unimodal function over a range, especially a continuous one
  (golden-section search is the refined version).
- For a peak in an integer array, binary search on the slope (`a[mid] < a[mid + 1]`) needs fewer
  comparisons; ternary search is shown here because it generalises to functions.
- Not on arrays with plateaus (equal neighbours): see below.

## Usage
```js
import { ternarySearch } from './ternary-search.js';

ternarySearch([1, 3, 5, 7, 6, 2]);   // 3
ternarySearch([10, 9, 8]);           // 0 (strictly decreasing is unimodal too)
ternarySearch([]);                   // throws RangeError
```

## Common mistakes
- Using it on data with plateaus: `[0, 0, 0, 0, 0, 0, 0, 9, 0]` returns 0, because `a[m1] === a[m2]`
  away from the peak cannot tell which side the peak is on.
- Moving `lo = m1` / `hi = m2` (not `± 1`) with the loop condition `lo < hi`: it can stop shrinking.
- Looping down to `lo === hi` with third-points: for ranges of 2-3 elements m1 and m2 coincide
  with the ends; scanning the last few elements is simpler and safe.

## How to run
`ternary-search.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/searching/ternarysearch/ternary-search.js
```

## Related lessons
[binarysearch](../binarysearch/README.md) · [binarysearchonanswer](../binarysearchonanswer/README.md)
