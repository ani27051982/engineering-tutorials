# Pair sum (two sum on a sorted array)

Find indices `[i, j]` (`i < j`) of a **sorted** array whose values add up to a target.

File: [`pair-sum.js`](pair-sum.js) · API: `pairSum(sorted, target)` → `[i, j]` or `[]`

## How it works
1. Start with `i = 0` (smallest) and `j = n - 1` (largest).
2. While `i < j`: if the sum equals the target, return `[i, j]`; if it is too small,
   `i += 1` (only a bigger left value can help); if too large, `j -= 1`.
3. Each move discards a value that cannot be in any remaining pair, so no pair is skipped.

## Complexity
Time O(n), space O(1).

## When to use it
- Two-sum on sorted data; the building block of [three-sum](../threesum/README.md) and k-sum.
- Unsorted data: either sort first (O(n log n), indices change) or use a hash map (O(n) time, O(n) space).

## Usage
```js
import { pairSum } from './pair-sum.js';

pairSum([1, 2, 4, 7, 11, 15], 15);   // [2, 4] (4 + 11)
pairSum([5], 10);                    // [] (an element cannot pair with itself)
```

## Common mistakes
- `i <= j`: an element would pair with itself.
- Running it on unsorted input: the "move left if too small" argument no longer holds.
- Returning values instead of indices (the shared fixtures expect indices).

## How to run
`pair-sum.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/twopointers/pairsum/pair-sum.js
```
