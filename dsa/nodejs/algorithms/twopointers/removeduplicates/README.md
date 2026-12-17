# Remove duplicates from a sorted array

Return a new array with each value of a sorted array kept once. A slow pointer
(the write position) trails a fast pointer that scans ahead.

File: [`remove-duplicates.js`](remove-duplicates.js) · API: `removeDuplicates(sorted)` → new array

## How it works
1. Scan `fast = 0 .. n-1`.
2. Keep `sorted[fast]` if it is the first element or differs from `sorted[fast - 1]`;
   in a sorted array all copies of a value are adjacent, so this keeps exactly one of each.
3. The end of the output array plays the role of the slow pointer (in the in-place
   variant you would write `a[slow++] = a[fast]`).

## Complexity
Time O(n), space O(n) for the result. The input is not mutated.

## When to use it
- De-duplicating sorted data, compacting arrays in place (slow pointer = write index),
  merging sorted lists without repeats.

## Usage
```js
import { removeDuplicates } from './remove-duplicates.js';

removeDuplicates([0, 0, 1, 1, 1, 2]);   // [0, 1, 2]
```

## Common mistakes
- Running it on unsorted data: only *adjacent* duplicates are removed.
- Comparing with the last *kept* element vs the previous element: equivalent when sorted,
  but mixing both styles invites off-by-one bugs.
- Mutating the caller's array when the contract promises a new one.

## How to run
`remove-duplicates.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/twopointers/removeduplicates/remove-duplicates.js
```
