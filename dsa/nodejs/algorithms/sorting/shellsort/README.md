# Shell sort

Insertion sort is fast on nearly sorted data but slow when elements must travel
far, because it moves them one position at a time. Shell sort first runs
insertion sort on elements that are `gap` apart, for a shrinking sequence of
gaps, so far-away elements jump many positions at once. The last pass (gap 1)
is a plain insertion sort on an almost sorted array.

File: [`shell-sort.js`](shell-sort.js) · API: `shellSort(xs, compare?)` → new sorted array

## How it works
1. Gap sequence: Shell's original `n/2, n/4, ..., 1` (integer halving). This lesson uses it.
2. For each gap, do a "gapped insertion sort": for `i = gap .. n-1`, shift `a[i]`
   left in steps of `gap` past every larger element.
3. The final gap is 1, so the result is sorted whatever the earlier gaps did.

```
[9, 8, 7, 6, 5, 4]  gap 3 → [6, 5, 4, 9, 8, 7]  gap 1 → [4, 5, 6, 7, 8, 9]
```

## Complexity
| Gap sequence | Worst time | Typical | Extra space | Stable |
|---|---|---|---|---|
| Shell (n/2^k), used here | O(n^2) | about O(n^1.3) | O(1)* | no |
| Knuth (1, 4, 13, 40, …) | O(n^1.5) | better | O(1)* | no |
| Ciura (1, 4, 10, 23, 57, 132, …) | unknown | best known in practice | O(1)* | no |

\* plus the O(n) copy. Any gap sequence ending in 1 gives the same sorted output.

## When to use it
- Embedded or memory-tight code that needs something much faster than O(n^2) sorts without recursion or extra memory.
- Not when stability matters, and not when a library sort is available.

## Usage
```js
import { shellSort } from './shell-sort.js';

shellSort([9, 8, 7, 6, 5, 4]);   // [4, 5, 6, 7, 8, 9]
```

## Common mistakes
- A gap sequence that does not end in 1: the array is then only "gap-sorted", not sorted.
- Expecting stability: a long gapped move can jump an element over an equal one.
- Comparing `a[j]` instead of the saved `value` while shifting (the slot was overwritten).

## How to run
`shell-sort.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/shellsort/shell-sort.js
```

## Related lessons
[insertionsort](../insertionsort/README.md) (the inner loop) · [timsort](../timsort/README.md) ·
[heapsort](../heapsort/README.md) (another in-place O(1)-memory choice)
