# Heap sort

Turn the array into a **max-heap** in place, then repeatedly swap the maximum
(the root) to the end and restore the heap on the shrinking prefix.

File: [`heap-sort.js`](heap-sort.js) · API: `heapSort(xs, compare?)` → new sorted array

## How it works
1. Copy the input. Treat it as a complete binary tree: children of `i` are `2i+1` and `2i+2`.
2. Heapify bottom-up: sift down every internal node from `floor(n/2) - 1` to `0`. This costs O(n) in total.
3. For `end = n-1 .. 1`: swap `a[0]` (the max) with `a[end]`, then sift `a[0]` down within `a[0..end-1]`.
   Invariant: `a[0..end-1]` is a max-heap and `a[end..]` holds the largest values in order.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(1) beyond the O(n) copy | no |

## When to use it
- A hard O(n log n) bound with O(1) extra memory (embedded systems, introsort's fallback).
- When you only need the top k elements: stop after k extractions.

## Usage
```js
import { heapSort } from './heap-sort.js';

heapSort([9, 7, 8, 1, 2, 3]);   // [1, 2, 3, 7, 8, 9]
```

## Common mistakes
- Building the heap by n inserts (O(n log n)) instead of bottom-up heapify (O(n)).
- Sifting down past `end`, pulling already-sorted elements back into the heap.
- Off-by-one child indices when the array is 1-based in a textbook but 0-based in code.

## How to run
`heap-sort.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/heapsort/heap-sort.js
```
