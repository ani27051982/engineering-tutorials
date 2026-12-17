# Bubble sort

Sweep the array left to right, swapping every adjacent pair that is out of
order. Each pass carries the largest remaining element to the end, like a
bubble rising. The simplest sort to explain, and almost never the right one to use.

File: [`bubble-sort.js`](bubble-sort.js) · API: `bubbleSort(xs, compare?)` → new sorted array

## How it works
1. Copy the input (it is never mutated).
2. For `end = n-1` down to `1`: walk `i = 0 .. end-1`; if `compare(a[i], a[i+1]) > 0`, swap them.
3. After the pass, `a[end]` holds its final value (the largest of `a[0..end]`), so the next pass stops one earlier.
4. If a pass made **no swap**, every neighbour pair is in order: stop early.

```
[5, 1, 4, 2]  pass 1 → [1, 4, 2, 5]  pass 2 → [1, 2, 4, 5]  pass 3: no swap → done
```

## Complexity
| Case | Time | Extra space | Stable |
|---|---|---|---|
| Best (already sorted) | O(n): one pass, no swap | O(1)* | yes |
| Average / worst | O(n^2) comparisons and swaps | O(1)* | yes |

\* plus the O(n) copy that keeps the input untouched.

## When to use it
- Teaching: it shows invariants, early exit and stability in ten lines.
- Checking that an almost-sorted tiny array is sorted (one pass).
- Not for real data: insertion sort does the same job with fewer moves, and
  `Array.prototype.sort` (a stable Timsort in V8) beats both.

## Usage
```js
import { bubbleSort } from './bubble-sort.js';

bubbleSort([5, 1, 4, 2]);                                   // [1, 2, 4, 5]
bubbleSort([[1, 'b'], [0, 'x'], [1, 'a']], (p, q) => p[0] - q[0]);
// [[0, 'x'], [1, 'b'], [1, 'a']]  (stable: 'b' stays before 'a')
```

## Common mistakes
- Swapping on `>=` instead of `>`: equal neighbours swap and the sort is no longer stable.
- Forgetting the early exit: sorted input then costs O(n^2) instead of O(n).
- Running every pass to `n-1`: correct, but wastes the comparisons against the already-final tail.

## How to run
`bubble-sort.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/bubblesort/bubble-sort.js
```

## Related lessons
[insertionsort](../insertionsort/README.md) (same O(n^2), fewer moves) ·
[selectionsort](../selectionsort/README.md) · [timsort](../timsort/README.md) (what real libraries use)
