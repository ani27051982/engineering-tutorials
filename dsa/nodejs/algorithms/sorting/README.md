# Sorting

Five algorithms that every programmer should be able to explain. All of them
return a **new** array and never mutate their input.

File: [`sorting.js`](sorting.js)

| Function | Best | Average | Worst | Extra space | Stable | Notes |
|---|---|---|---|---|---|---|
| `insertionSort` | O(n) | O(n^2) | O(n^2) | O(1)* | yes | great for tiny or nearly sorted input |
| `mergeSort` | O(n log n) | O(n log n) | O(n log n) | O(n) | yes | predictable; basis of TimSort |
| `quickSort` | O(n log n) | O(n log n) | O(n^2) (unlikely) | O(log n) | no | median-of-three pivot, three-way partition, recurse on the smaller side |
| `heapSort` | O(n log n) | O(n log n) | O(n log n) | O(1)* | no | guaranteed bound without extra memory |
| `countingSort` | O(n + k) | O(n + k) | O(n + k) | O(k) | yes | integers only, k = max - min + 1 |

\* plus the O(n) copy we make so the input is never mutated.

## When to use which
- Everyday code: the language's built-in sort (`Array.prototype.sort` with a comparator).
- Need stability (sorting records by a second key): merge sort or insertion sort.
- Memory-tight with a hard O(n log n) guarantee: heap sort.
- Small integer range (ages, scores 0-100): counting sort.

## API
`insertionSort(xs, compare?)`, `mergeSort(xs, compare?)`, `quickSort(xs, compare?)`,
`heapSort(xs, compare?)` take an optional comparator with the `Array#sort`
contract (negative / 0 / positive); the default is numeric ascending (`ascending`).
`countingSort(xs)` takes integers only and throws `TypeError` otherwise.

## Usage

```js
import { mergeSort, quickSort, countingSort } from './sorting.js';

mergeSort([10, 9, 100, 1]);                    // [1, 9, 10, 100]
quickSort(['b', 'a'], (x, y) => x.localeCompare(y)); // ['a', 'b']
countingSort([3, -1, 2, -1]);                  // [-1, -1, 2, 3]
```

## Common mistakes
- `[10, 9, 100].sort()` without a comparator sorts as **strings**: `[10, 100, 9]`.
- Quick sort with the first element as pivot: O(n^2) and n-deep recursion on sorted
  input. 10,000 sorted numbers overflow the stack (named regression test).
- Two-way partitioning with many equal keys: quadratic. The three-way partition fixes it.
- Merge sort taking from the right half on ties breaks stability; use `<= 0`.
- Mutating the caller's array when the contract says "return a new one".
