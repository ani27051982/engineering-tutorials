# Maximum sum subarray of size k

Find the largest sum of `k` consecutive elements.

File: [`max-sum-subarray.js`](max-sum-subarray.js) · API: `maxSumSubarray(nums, k)` → number

## How it works
1. Sum the first `k` elements: that is the first window, and the best so far.
2. Slide the window one step right: add the element that enters (`nums[i]`) and subtract the
   one that leaves (`nums[i - k]`). Each step is O(1) instead of re-summing `k` values.
3. Keep the maximum.

Example: `[2, 1, 5, 1, 3, 2]`, `k = 3` → windows 8, 7, 9, 6 → **9**.

## Complexity
| | time | space |
|---|---|---|
| sliding window | O(n) | O(1) |
| re-sum every window | O(n·k) | O(1) |

## When to use it
- Fixed-size moving statistics: rolling sums and averages over the last `k` readings,
  throughput per minute, best `k`-day streak.
- For the best window of *any* length, use Kadane's algorithm instead.

## Usage
```js
import { maxSumSubarray } from './max-sum-subarray.js';

maxSumSubarray([2, 1, 5, 1, 3, 2], 3);   // 9
maxSumSubarray([-8, -7, -9], 1);         // -7
maxSumSubarray([1, 2], 3);               // throws RangeError
```

## Common mistakes
- Starting `best` at 0: an all-negative array then reports 0, which is not any window's sum.
- Loop bound `i < n - 1` (or similar) that drops the last window.
- Accepting `k > n` or `k = 0` silently.

## How to run
`max-sum-subarray.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/slidingwindow/maxsumsubarray/max-sum-subarray.js
```

## Related lessons
[longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md) (a variable-size window),
[rabinkarp](../../stringmatching/rabinkarp/README.md) (a rolling hash is a sliding window too).
