# Insertion sort

Sorts the way most people sort a hand of cards: keep a sorted prefix and insert
the next element into its place in that prefix.

File: [`insertion-sort.js`](insertion-sort.js) · API: `insertionSort(xs, compare?)` → new sorted array

## How it works
1. Copy the input (the caller's array is never mutated).
2. For `i = 1 .. n-1`, take `value = a[i]`; the prefix `a[0..i-1]` is already sorted.
3. Walk left from `j = i - 1`, shifting every element **greater than** `value` one slot right.
4. Drop `value` into the gap at `j + 1`. The prefix `a[0..i]` is now sorted.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (already sorted) | O(n^2) | O(n^2) (reversed) | O(1) beyond the O(n) copy | yes |

## When to use it
- Tiny arrays (a few dozen elements): low overhead beats O(n log n) algorithms.
- Nearly sorted data: each element moves only a little, so it runs close to O(n).
- As the small-run finisher inside hybrid sorts (TimSort, introsort).

## Usage
```js
import { insertionSort } from './insertion-sort.js';

insertionSort([3, 1, 2]);                                  // [1, 2, 3]
insertionSort(['b', 'a'], (x, y) => x.localeCompare(y));   // ['a', 'b']
```

## Common mistakes
- Shifting while `compare(a[j], value) >= 0`: equal elements jump over each other and the sort is no longer stable.
- Swapping at every step instead of shifting and writing once: correct but three times the writes.
- Forgetting the `j >= 0` guard and reading `a[-1]` (`undefined` in JavaScript, so no error, just wrong results).

## How to run
`insertion-sort.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/insertionsort/insertion-sort.js
```
