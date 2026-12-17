# Quickselect

Find the k-th smallest value without sorting everything. Like quick sort, but after each
partition it continues into **one** side only.

File: [`quickselect.js`](quickselect.js) · API: `quickselect(items, k)` → value (k is 1-based)

## How it works
1. Copy the input. Keep a window `[lo, hi]` that contains the target index `k - 1`.
2. Partition the window around a pivot (here Lomuto with the last element): values smaller than
   the pivot move to the front, then the pivot is swapped into position `store`. It is now
   exactly where it would be in the sorted array.
3. If `store === k - 1`, the pivot is the answer. If `store < k - 1`, continue in
   `[store + 1, hi]`; otherwise in `[lo, store - 1]`.

Example: `[3, 2, 1, 5, 6, 4]`, `k = 2` → `2`.

## Complexity
| pivot rule | average | worst | extra space |
|---|---|---|---|
| last element (this lesson) | O(n) | O(n^2) (sorted input) | O(1) + copy |
| random | O(n) expected | O(n^2), very unlikely | O(1) + copy |
| median of medians | O(n) | O(n) | O(log n) |

Average O(n) because the window shrinks geometrically: n + n/2 + n/4 + ... ≈ 2n.

## When to use it
- Medians, percentiles, "top k" thresholds on unsorted data, in one pass of expected linear time.
- If you need *all* of the k smallest in order, use a heap (O(n log k)) or sort.
- If you query many ranks on the same data, sort once instead.

## Usage
```js
import { quickselect } from './quickselect.js';

quickselect([3, 2, 1, 5, 6, 4], 2);   // 2
quickselect([7, 7, 7], 3);            // 7 (duplicates count separately)
quickselect([1, 2, 3], 0);            // throws RangeError (k is 1-based)
```

## Common mistakes
- Treating `k` as 0-based (off by one rank).
- Recursing into both sides: that is quick sort, O(n log n).
- A Hoare-style partition that never moves on all-equal input: an infinite loop.
- Partitioning the caller's array in place without saying so.

## How to run
`quickselect.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/divideandconquer/quickselect/quickselect.js
```

## Related lessons
[quicksort](../../sorting/quicksort/README.md), [heap](../../../datastructures/heap/README.md),
[mergesort (inversions)](../mergesort/README.md).
