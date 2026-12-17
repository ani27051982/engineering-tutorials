# Container with most water

Given wall heights, pick two walls that, with the x-axis, hold the most water:
maximise `(j - i) * min(h[i], h[j])`.

File: [`container-with-most-water.js`](container-with-most-water.js) · API: `maxArea(heights)` → number

## How it works
1. Start with the widest container: `i = 0`, `j = n - 1`.
2. Record the area, then move the **shorter** wall inward.
3. Why that is safe: the area is limited by the shorter wall, and every container that keeps
   it is narrower, so none can beat the current one. Moving the taller wall can never help.

## Complexity
Time O(n), space O(1). Fewer than two walls give 0.

## When to use it
- This exact problem, and as the model for "shrink from the side that limits the answer" arguments.

## Usage
```js
import { maxArea } from './container-with-most-water.js';

maxArea([1, 8, 6, 2, 5, 4, 8, 3, 7]);   // 49
```

## Common mistakes
- Moving the taller wall: the area can only shrink, and the optimum is missed.
- Checking all pairs: O(n^2).
- Confusing it with "trapping rain water", which sums water over every column.

## How to run
`container-with-most-water.js` ends with a small `main()` demo that prints each step. It
runs only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/twopointers/containerwithmostwater/container-with-most-water.js
```
