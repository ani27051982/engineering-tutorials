# Fractional knapsack

Like the 0/1 knapsack, but any fraction of an item may be taken (gold dust rather than gold
bars). Maximise the total value within the capacity.

File: [`fractional-knapsack.js`](fractional-knapsack.js) ·
API: `fractionalKnapsack(weights, values, capacity)` → best value (a float)

## How it works
1. Sort the items by value per unit of weight, highest first. Compare `v[i]/w[i]` with
   `v[j]/w[j]` as `v[i]*w[j]` vs `v[j]*w[i]` so integers are compared exactly.
2. Take whole items while they fit.
3. Take the fitting fraction of the next item (`room / w` of it, worth `v * room / w`) and stop.

Example: weights `[10, 20, 30]`, values `[60, 100, 120]`, capacity 50 → ratios 6, 5, 4;
take items 0 and 1 whole (160) and 20/30 of item 2 (80): **240**.

Why greedy works here and not for 0/1: any unit of capacity holding a lower ratio than some
unit left outside can be exchanged for a gain. In 0/1 you cannot split items to exchange.

## Complexity
Time O(n log n) (the sort), space O(n).

## When to use it
- Divisible resources: filling a tank from fuel sources, allocating a budget across
  continuous investments, loading bulk goods.
- Not for indivisible items: use the [0/1 knapsack](../../dynamicprogramming/knapsack/README.md) DP.
- As an upper bound in branch-and-bound for the 0/1 knapsack.

## Usage
```js
import { fractionalKnapsack } from './fractional-knapsack.js';

fractionalKnapsack([10, 20, 30], [60, 100, 120], 50);   // 240
fractionalKnapsack([3], [10], 1);                       // 3.3333333333333335
fractionalKnapsack([0], [5], 3);                        // throws RangeError
```

## Common mistakes
- Integer division when computing the fraction (in languages with integer types): `10/3` becomes 3.
- Sorting by value or by weight alone instead of the ratio.
- Comparing ratios as floats and misordering nearly equal ones (harmless for the total, but
  cross-multiplication is exact and just as easy).
- Using it for the 0/1 problem.

## How to run
`fractional-knapsack.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/greedy/fractionalknapsack/fractional-knapsack.js
```

## Related lessons
[knapsack (0/1, DP)](../../dynamicprogramming/knapsack/README.md),
[activityselection](../activityselection/README.md).
