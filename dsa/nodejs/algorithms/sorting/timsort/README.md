# Timsort (simplified)

The hybrid sort behind Python's `sorted()`, Java's object sort and V8's
`Array.prototype.sort`. Real data often contains already-sorted stretches
("runs"); Timsort finds them, makes short ones longer with insertion sort, and
merges runs in a carefully balanced order. Sorted input costs only O(n).

File: [`tim-sort.js`](tim-sort.js) · API: `timSort(xs, compare?)` → new sorted array, `TIM_SORT_MIN_RUN` (32)

## How it works
1. **Natural run** from position `lo`: either non-descending (`a[i] <= a[i+1]`)
   or STRICTLY descending (`a[i] > a[i+1]`). A strictly descending run is reversed in place.
2. **Minimum length**: if the run is shorter than `min(32, remaining)`, extend it
   with *binary insertion sort* (binary search for the insertion point, after equal keys).
3. **Run stack**: push `{ start, length }`. With lengths `…, W, Z, Y, X` (X on top), merge while
   - `Z <= Y + X` or `W <= Z + Y` → merge Y with the smaller of Z and X;
   - else `Y <= X` → merge Y and X.
   These invariants keep run lengths growing like Fibonacci numbers, so the stack
   is O(log n) deep and every merge joins runs of similar size.
4. At the end, merge the remaining runs (middle run with its smaller neighbour).
5. Merges copy only the left run and take from it on ties, so the sort is stable.

Simplifications versus production Timsort: MIN_RUN fixed at 32 (CPython picks
32..64 from n) and no *galloping* mode (exponential search inside a merge when
one run keeps winning). Neither changes the output, only the speed.

## Complexity
| Case | Time | Extra space | Stable |
|---|---|---|---|
| Already sorted / reverse sorted | O(n): one run, no merge | O(1)* | yes |
| Worst / average | O(n log n) | O(n) | yes |

\* plus the O(n) copy.

## When to use it
- It already is the default in most standard libraries: prefer `Array.prototype.sort` with a comparator.
- Write your own only to learn, or in a language whose library sort is unstable.

## Usage
```js
import { timSort } from './tim-sort.js';

timSort([5, 4, 3, 2, 1, 6, 7, 8]);                          // [1, 2, 3, 4, 5, 6, 7, 8]
timSort([[5, 'a'], [5, 'b'], [4, 'c']], (p, q) => p[0] - q[0]);
// [[4, 'c'], [5, 'a'], [5, 'b']]
```

## Common mistakes
- Reversing a NON-strict descending run (`5a 5b 4`): equal keys swap and stability is lost.
- Insertion point at the lower bound (before equal keys) in binary insertion sort: unstable.
- Checking only the top three runs: the original 2002 invariant check misses cases found in 2015
  (Java's `TimSort` could throw `ArrayIndexOutOfBoundsException`); check W as well.
- Taking from the right run on ties when merging.

## How to run
`tim-sort.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/timsort/tim-sort.js
```

## Related lessons
[mergesort](../mergesort/README.md) (the merge step) · [insertionsort](../insertionsort/README.md)
(short runs) · [searching/binarysearch](../../searching/binarysearch/README.md) (upper bound for insertion)
