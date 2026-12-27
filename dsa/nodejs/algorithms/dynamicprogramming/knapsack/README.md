# 0/1 knapsack

Choose a subset of items (each used at most once) with total weight <= capacity
and the maximum total value.

File: [`knapsack.js`](knapsack.js) · API: `knapsack(weights, values, capacity)` → maximum value

## How it works
1. `best[c]` = best value with capacity `c` using the items seen so far; all 0 at first.
2. For each item `(w, v)`, for `c` from `capacity` **down to** `w`:
   `best[c] = max(best[c], best[c - w] + v)`.
3. Scanning downward means `best[c - w]` still describes the items *before* this one,
   so the item is used at most once.

## Complexity
Time O(n * capacity), space O(capacity). This is pseudo-polynomial: it grows with the
numeric value of `capacity`, not its number of digits.

## When to use it
- Budget allocation, picking cargo, choosing features under a cost limit, subset-sum style problems.

## Usage
```js
import { knapsack } from './knapsack.js';

knapsack([1, 3, 4, 5], [1, 4, 5, 7], 7);   // 9 (items of weight 3 and 4)
knapsack([2], [3], 4);                     // 3 (not 6: one copy only)
```

## Common mistakes
- Scanning capacities upward with a 1-D table: items get reused (that solves the *unbounded* knapsack).
- Greedy by value/weight ratio: optimal only for the *fractional* knapsack ([fractionalknapsack](../../greedy/fractionalknapsack/README.md)).
- Totals above 2^53 - 1: doubles do not wrap like 32-bit integers (two items worth 2·10^9 give
  4·10^9 here), but past 2^53 they round without a warning. The lesson throws `RangeError` instead.
- Mismatched `weights` and `values` lengths, or a negative capacity: `RangeError`.

## How to run
`knapsack.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/dynamicprogramming/knapsack/knapsack.js
```
