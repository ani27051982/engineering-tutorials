# Bucket sort

Spread the elements over `n` equal-width buckets by value, sort each (small)
bucket, and concatenate. With evenly spread keys every bucket holds about one
element, so the whole sort is linear on average.

File: [`bucket-sort.js`](bucket-sort.js) · API: `bucketSort(xs, keyOf?)` → new array sorted by integer key

## How it works
1. `n = xs.length` buckets over the key range `[min, max]`; `width = max - min + 1`.
2. Put each element, in input order, into bucket `floor((key - min) * n / width)`.
   This is in `[0, n-1]` because `key - min < width`. The code still caps it at `n - 1`,
   because rounding can lift it to `n` for a span above 2^52.
3. Insertion-sort every bucket (stable), then concatenate buckets 0..n-1.

```
[29, 25, 3, 49, 9]  min 3, width 47, n 5
bucket = floor((key-3)*5/47): 29→2  25→2  3→0  49→4  9→0
buckets [3, 9] [] [29, 25] [] [49] → sort each → 3 9 25 29 49
```

## Complexity
| Case | Time | Extra space | Stable |
|---|---|---|---|
| Uniformly spread keys | O(n) expected | O(n) | yes |
| All keys in one bucket | O(n^2) (insertion sort) | O(n) | yes |

## When to use it
- Keys known to be roughly uniform over a range (hash values, random IDs, sensor readings).
- Not for clustered data: one bucket gets everything and you pay insertion sort's O(n^2).

## Usage
```js
import { bucketSort } from './bucket-sort.js';

bucketSort([29, 25, 3, 49, 9]);   // [3, 9, 25, 29, 49]
bucketSort([-1e9, 1e9, 0]);       // [-1000000000, 0, 1000000000]
```

## Common mistakes
- Dividing by `max - min` instead of `max - min + 1`: the maximum lands in bucket `n`, past the end.
- Dividing before multiplying (`(key - min) / width * n` with integer division) puts everything in bucket 0.
- 32-bit overflow of `(key - min) * n` in typed languages (it reaches n · 2·10^9 here): use 64 bits.
- Trusting the formula alone in floating point: keys `[2**52, -(2**52)]` give index 2 for 2 buckets.
- An unstable inner sort (or `>=` in the insertion step) makes the whole sort unstable.

## How to run
`bucket-sort.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/bucketsort/bucket-sort.js
```

## Related lessons
[insertionsort](../insertionsort/README.md) (sorts each bucket) · [radixsort](../radixsort/README.md) ·
[countingsort](../countingsort/README.md) (one bucket per value)
