# Interpolation search

Binary search always probes the middle. Interpolation search probes where the
target **should** be if the values grow evenly, like opening a dictionary near
the back to find "zebra". On uniformly spread data it needs only O(log log n) probes.

File: [`interpolation-search.js`](interpolation-search.js) · API: `interpolationSearch(sorted, target)` → leftmost index or -1

## How it works
1. `lo = 0, hi = n - 1`. Loop while `lo <= hi` and `sorted[lo] <= target <= sorted[hi]`.
2. Probe:
   - if `sorted[lo] === sorted[hi]` the whole range is one value equal to the target: `pos = lo`
     (avoids dividing by zero);
   - else `pos = lo + floor((target - sorted[lo]) * (hi - lo) / (sorted[hi] - sorted[lo]))`.
3. Hit: step left while `sorted[pos - 1] === target` and return `pos` (leftmost).
   `sorted[pos] < target` → `lo = pos + 1`, else `hi = pos - 1`.
4. Leaving the loop means the target is not there: -1.

```
sorted = [10, 20, 30, 40, 50, 60, 70, 80, 90, 100], target 70
pos = 0 + (70 - 10) * 9 / 90 = 6 → hit at the first probe
```

## Complexity
| Data | Time | Space |
|---|---|---|
| Uniformly spread values | O(log log n) expected | O(1) |
| Skewed values (e.g. 1, 2, 4, 8, … 2^k) | O(n) worst | O(1) |
| Many duplicates of the target | + O(number of copies) for the leftmost step | O(1) |

## When to use it
- Large sorted arrays of roughly uniform numeric keys (IDs, timestamps).
- Not on skewed data, and not on non-numeric keys (the formula needs arithmetic on the values).

## Usage
```js
import { interpolationSearch } from './interpolation-search.js';

interpolationSearch([10, 20, 30, 40, 50, 60, 70, 80, 90, 100], 70); // 6
interpolationSearch([5, 5, 5, 5], 5);                              // 0 (no division by zero)
interpolationSearch([1, 2, 4, 8, 16], 3);                          // -1
```

## Common mistakes
- Dividing by `sorted[hi] - sorted[lo]` when it is 0 (all values equal): division by zero.
- Dropping the range check `sorted[lo] <= target <= sorted[hi]`: the probe can land outside `[lo, hi]`.
- 32-bit overflow of `(target - sorted[lo]) * (hi - lo)` in typed languages; in JavaScript the
  product loses precision past 2^53, so the lesson falls back to BigInt there.
- Returning the first hit instead of stepping left: not the leftmost copy.

## How to run
`interpolation-search.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/searching/interpolationsearch/interpolation-search.js
```

## Related lessons
[binarysearch](../binarysearch/README.md) · [jumpsearch](../jumpsearch/README.md) ·
[exponentialsearch](../exponentialsearch/README.md)
