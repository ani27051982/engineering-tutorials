# Quick sort

Pick a **pivot**, partition the array into "less than", "equal to" and
"greater than" the pivot, then sort the outer parts. This version uses a
median-of-three pivot, a three-way (Dutch national flag) partition, and
recurses only into the smaller side.

File: [`quick-sort.js`](quick-sort.js) · API: `quickSort(xs, compare?)` → new sorted array

## How it works
1. Copy the input; work on the range `lo..hi` of the copy.
2. Pivot = median of the first, middle and last element (cheap, and defeats sorted input).
3. Partition with three pointers `lt`, `i`, `gt` so that
   `a[lo..lt-1] < pivot`, `a[lt..gt] == pivot`, `a[gt+1..hi] > pivot`.
4. Recurse into the **smaller** of the two outer parts, then loop on the larger one
   (manual tail-call elimination) so the stack depth stays O(log n).

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (all keys equal) | O(n log n) | O(n^2) (very unlikely here) | O(log n) stack | no |

## When to use it
- General-purpose in-memory sorting where stability does not matter; usually the fastest in practice.
- Its partition step alone answers "k-th smallest" (quickselect).

## Usage
```js
import { quickSort } from './quick-sort.js';

quickSort([5, 3, 9, 1]);                                // [1, 3, 5, 9]
quickSort(['b', 'a'], (x, y) => x.localeCompare(y));    // ['a', 'b']
```

## Common mistakes
- First-element pivot: O(n^2) and n-deep recursion on sorted input; 10,000 sorted
  numbers overflow Node's stack (named regression test).
- Two-way partition with many equal keys: quadratic (named regression test with 50,000 equal values).
- Recursing into both sides: worst-case depth O(n) even with a good pivot rule.
- Expecting stability: equal elements can be reordered.

## How to run
`quick-sort.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/quicksort/quick-sort.js
```
