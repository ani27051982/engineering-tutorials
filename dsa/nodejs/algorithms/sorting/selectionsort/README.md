# Selection sort

Repeatedly **select** the smallest element of the unsorted part and swap it to
the front of that part.

File: [`selection-sort.js`](selection-sort.js) · API: `selectionSort(xs, compare?)` → new sorted array

## How it works
1. Copy the input.
2. For `i = 0 .. n-2`: scan `a[i..n-1]` for the minimum (the FIRST one on ties, strict `<`).
3. Swap it into `a[i]`. Invariant: `a[0..i]` now holds the `i+1` smallest values in final order.

```
[3, 1, 2]  i=0: min 1 → [1, 3, 2]   i=1: min 2 → [1, 2, 3]
```

## Complexity
| Case | Time | Swaps | Extra space | Stable |
|---|---|---|---|---|
| Every case | O(n^2) comparisons | at most n - 1 | O(1)* | no |

\* plus the O(n) copy.

## When to use it
- When writes are much more expensive than reads (at most n - 1 swaps, e.g. flash memory).
- Otherwise never: it does not even notice that its input is already sorted.

## Usage
```js
import { selectionSort } from './selection-sort.js';

selectionSort([3, 1, 2]);   // [1, 2, 3]
```

## Common mistakes
- Believing it is stable: `[2a, 2b, 1]` swaps `1` with `2a`, giving `[1, 2b, 2a]`.
- Updating the minimum on `<=`: picks the LAST minimum, still correct, still unstable, and does extra work.
- Swapping inside the inner loop (that turns it into a slow exchange sort).

## How to run
`selection-sort.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/selectionsort/selection-sort.js
```

## Related lessons
[bubblesort](../bubblesort/README.md) · [insertionsort](../insertionsort/README.md) ·
[heapsort](../heapsort/README.md) (selection sort with a heap to find the minimum fast)
