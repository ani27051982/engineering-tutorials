# Merge sort: counting inversions

An **inversion** is a pair of positions `i < j` with `items[i] > items[j]`. Counting them
measures how unsorted a list is (it equals the number of swaps bubble sort would make, and
compares two rankings: the Kendall tau distance). Checking every pair is O(n^2); merge sort
counts them in O(n log n) as a by-product of sorting.

File: [`merge-sort-inversions.js`](merge-sort-inversions.js) ·
API: `mergeSortCountInversions(items)` → `{ sorted, inversions }`

(The plain sorting lesson is [sorting/mergesort](../../sorting/mergesort/README.md); this one
shows the same algorithm as a divide-and-conquer pattern.)

## How it works
1. **Divide**: split the list in two halves.
2. **Conquer**: recursively sort each half and count the inversions inside it.
3. **Combine**: merge the two sorted halves. Inversions *across* the halves are found here:
   when the next smallest value is `right[j]`, it is smaller than **every** value still waiting
   in the left half, so add `left.length - i` at once.
4. On equal values take from the left half: equal values are not an inversion.

Example: `[2, 4, 1, 3, 5]` has 3 inversions: (2,1), (4,1), (4,3).

## Complexity
| | time | space |
|---|---|---|
| merge sort + counting | O(n log n) | O(n) |
| brute force over pairs | O(n^2) | O(1) |

## When to use it
- Similarity of two rankings (collaborative filtering, comparing search results).
- Measuring "sortedness" of data; the counting-during-merge trick also solves "count of smaller
  elements after self" and "reverse pairs" style problems.

## Usage
```js
import { mergeSortCountInversions } from './merge-sort-inversions.js';

mergeSortCountInversions([2, 4, 1, 3, 5]);   // { sorted: [1, 2, 3, 4, 5], inversions: 3 }
mergeSortCountInversions([2, 2, 2, 2]);      // { sorted: [2, 2, 2, 2], inversions: 0 }
```

## Common mistakes
- `<` instead of `<=` in the merge: equal values get counted (`[2, 2, 2, 2]` would give 6).
- Adding 1 instead of `left.length - i` when taking from the right half.
- Counting with a 32-bit integer: n = 100,000 reversed gives ~5·10^9 inversions.

## How to run
`merge-sort-inversions.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/divideandconquer/mergesort/merge-sort-inversions.js
```

## Related lessons
[sorting/mergesort](../../sorting/mergesort/README.md), [quickselect](../quickselect/README.md),
[closestpair](../closestpair/README.md).
