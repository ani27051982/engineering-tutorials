# Exponential search

Find a range that must contain the target by doubling an index (1, 2, 4, 8, …),
then binary-search inside that range. Its cost depends on where the answer IS,
not on how long the array is.

File: [`exponential-search.js`](exponential-search.js) · API: `exponentialSearch(sorted, target)` → leftmost index or -1

## How it works
1. Empty → -1. `bound = 1`; while `bound < n` and `sorted[bound] < target`: `bound *= 2`.
2. Everything before `bound / 2` was passed over and is `< target`; `sorted[bound]` (if it exists)
   is `>= target`. So the leftmost copy lies in `[bound / 2, min(bound, n - 1)]`.
3. Lower bound over the half-open range `[bound / 2, min(bound, n - 1) + 1)`; return the index if
   it holds the target, else -1.

```
sorted = [0, 3, 6, 9, 12, 15, 18, 21, 24], target 18
bound 1 (3 < 18) → 2 (6) → 4 (12) → 8 (24 >= 18) stop; lower bound in [4, 9) → 6
```

## Complexity
| Time | Space |
|---|---|
| O(log i), i = index of the answer | O(1) |

## When to use it
- Unbounded or huge sorted sequences (streams, infinite generators) where n is unknown.
- When the target is usually near the front (Timsort's galloping merges use this idea).
- On an ordinary array with no such bias plain binary search is just as good.

## Usage
```js
import { exponentialSearch } from './exponential-search.js';

exponentialSearch([0, 3, 6, 9, 12, 15, 18, 21, 24], 18); // 6
exponentialSearch([4, 4, 4], 4);                         // 0
exponentialSearch([], 1);                                // -1
```

## Common mistakes
- Starting with `bound = 0`: `0 * 2` stays 0 forever.
- Searching `[bound / 2, bound)` and forgetting that `bound` itself (or the last index `n - 1`)
  may hold the target: off-by-one misses the last element.
- Searching `[bound / 2, bound]` without clamping to `n - 1`: reads past the end.
- Using a "stop at first hit" binary search in step 3: not leftmost.

## How to run
`exponential-search.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/searching/exponentialsearch/exponential-search.js
```

## Related lessons
[binarysearch](../binarysearch/README.md) (`lowerBound`) · [jumpsearch](../jumpsearch/README.md) ·
[timsort](../../sorting/timsort/README.md)
