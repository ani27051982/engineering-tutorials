# Radix sort (LSD, base 10)

Sort integers digit by digit, starting from the **least significant digit**,
with a stable distribution into ten buckets per digit. No comparisons at all.

File: [`radix-sort.js`](radix-sort.js) · API: `radixSort(xs, keyOf?)` → new array sorted by integer key

## How it works
1. Compute every key, `min` and `max`. Shift each key: `shifted = key - min` (always `>= 0`).
2. `place = 1`. Repeat:
   - distribute the elements, in input order, into bucket `floor(shifted / place) % 10`;
   - concatenate buckets 0..9; `place *= 10`;
   - stop once `place > max - min` (every digit of the largest shifted key is used; at least one pass).
3. Whole elements move, never bare keys, so nothing needs to be "un-shifted".

Why it works: each pass is **stable**. After sorting on digit d, ties on that
digit keep the order of the earlier passes, so elements are ordered by their
last d+1 digits. After the last digit they are fully sorted.

```
170 45 75 90 802 24 2 66
ones:      170 90 802 2 24 45 75 66
tens:      802 2 24 45 66 170 75 90
hundreds:  2 24 45 66 75 90 170 802
```

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(d·(n + 10)), d = digits of `max - min` | O(n + 10) | yes |

## When to use it
- Many integers (or fixed-length strings, dates, IP addresses) with a bounded number of digits.
- With a larger base (256, 65536) it is one of the fastest sorts for 32/64-bit integer keys.
- Not for floats or arbitrary comparators, and not for few elements with huge keys.

## Usage
```js
import { radixSort } from './radix-sort.js';

radixSort([170, -45, 75, -90, 0]);               // [-90, -45, 0, 75, 170]
radixSort([[2, 'b'], [1, 'x'], [2, 'a']], (r) => r[0]);
// [[1, 'x'], [2, 'b'], [2, 'a']]  (stable)
```

## Common mistakes
- **Negative keys**: in JavaScript `-45 % 10` is `-5`, an invalid bucket index. Shift by `min` first.
- Making a pass unstable (e.g. placing left to right with end positions): later passes then scramble earlier ones.
- Starting from the most significant digit without recursion: MSD needs a different algorithm.
- Overflow in typed languages: `max - min` reaches 2·10^9 for keys in ±10^9; use 64-bit integers.
- Rounding in JavaScript: for safe integers of opposite sign `max - min` can reach 2^54, where
  `key - min` is rounded and neighbouring keys come out in the wrong order. When the span is not a
  safe integer the lesson sorts the negatives and the rest separately and joins them.

## How to run
`radix-sort.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/radixsort/radix-sort.js
```

## Related lessons
[countingsort](../countingsort/README.md) (the per-digit step) · [bucketsort](../bucketsort/README.md)
