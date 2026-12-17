# Merge sort

Divide and conquer: split the array in half, sort each half recursively, then
**merge** the two sorted halves with two pointers.

File: [`merge-sort.js`](merge-sort.js) · API: `mergeSort(xs, compare?)` → new sorted array,
`mergeSortedArrays(a, b, compare?)` → the merge step on its own.

## How it works
1. An array of length 0 or 1 is sorted: return a copy.
2. Split at `middle = floor(n / 2)` and merge-sort both halves.
3. Merge: keep one pointer per half; repeatedly copy the smaller front element
   (the **left** one on ties) to the output; when one half runs out, copy the rest of the other.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(n) | yes |

Recursion depth is only log2(n) (about 20 for a million elements), so it never overflows the stack.

## When to use it
- You need a guaranteed O(n log n) and **stability** (sorting records by a second key).
- Sorting linked lists or data that streams from disk (merging is sequential access).
- `mergeSortedArrays` alone: combining two already sorted lists in O(n + m).

## Usage
```js
import { mergeSort, mergeSortedArrays } from './merge-sort.js';

mergeSort([10, 9, 100, 1]);                 // [1, 9, 10, 100]
mergeSortedArrays([1, 4, 9], [2, 3, 10]);   // [1, 2, 3, 4, 9, 10]
```

## Common mistakes
- Taking from the right half on ties (`< 0` instead of `<= 0`): breaks stability.
- Forgetting to copy the leftover tail of one half after the main merge loop.
- Allocating new arrays at every level without realising the O(n) memory cost.

## How to run
`merge-sort.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/mergesort/merge-sort.js
```
