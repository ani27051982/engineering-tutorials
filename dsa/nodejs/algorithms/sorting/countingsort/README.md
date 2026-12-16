# Counting sort

A non-comparison sort for integers: count how many times each value occurs,
then write the values out in increasing order.

File: [`counting-sort.js`](counting-sort.js) · API: `countingSort(xs)` → new sorted array (integers only)

## How it works
1. Find `min` and `max`; let `k = max - min + 1`.
2. Make `counts` of length k; for each x, `counts[x - min] += 1` (the shift by `min` handles negatives).
3. Walk `counts` in order and emit each value `offset + min` as many times as it was counted.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(n + k) | O(k) | yes (equal integers are indistinguishable here) |

It beats the O(n log n) lower bound for comparison sorts, but only when k is small relative to n.

## When to use it
- Small integer ranges: ages, exam scores 0-100, bytes, digits (it is the inner step of radix sort).
- Not for floats, strings or a huge range (k = 10^9 would allocate a gigantic array).

## Usage
```js
import { countingSort } from './counting-sort.js';

countingSort([3, -1, 2, -1]);   // [-1, -1, 2, 3]
countingSort([1.5]);            // throws TypeError
```

## Common mistakes
- Indexing `counts[x]` without subtracting `min`: negative numbers break it.
- Using `Math.min(...xs)` on very large arrays: spreading hundreds of thousands of
  arguments can throw `RangeError`; a plain loop does not.
- Using it on a sparse wide range, where memory explodes.
