# Counting sort

A non-comparison sort for integer keys: count how many times each key occurs,
turn the counts into positions, and drop every element straight into its slot.

File: [`counting-sort.js`](counting-sort.js) · API: `countingSort(xs, keyOf?)` → new array sorted by integer key

## How it works
1. Compute every key, `min` and `max`; let `k = max - min + 1`.
2. `counts` of length k: for each key, `counts[key - min] += 1` (the shift by `min` handles negatives).
3. Prefix sums: `counts[i] += counts[i - 1]`, so `counts[i]` is one past the last slot for key `min + i`.
4. Walk the input **right to left**: `counts[key - min] -= 1`, then `out[counts[key - min]] = element`.
   The last of several equal keys takes the last slot, so equal keys keep their
   input order: that right-to-left walk is what makes counting sort **stable**.

```
keys [3, 1, 3, 2]   min 1, k 3
counts  [1, 1, 2]   prefix → [1, 2, 4]
place right→left: 2 → slot 1, 3 → slot 3, 1 → slot 0, 3 → slot 2  →  [1, 2, 3, 3]
```

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(n + k) | O(n + k) | yes |

It beats the O(n log n) lower bound for comparison sorts, but only when k is small relative to n.

## When to use it
- Small integer ranges: ages, exam scores 0-100, bytes, digits (it is the inner step of radix sort).
- Sorting records by a small integer field while keeping ties in order (stable).
- Not for floats, strings or a huge range (k = 2·10^9 would allocate a gigantic array):
  that is why it is excluded from the wide-range fixtures.

## Usage
```js
import { countingSort } from './counting-sort.js';

countingSort([3, -1, 2, -1]);                              // [-1, -1, 2, 3]
countingSort([[1, 'b'], [0, 'x'], [1, 'a']], (r) => r[0]); // [[0, 'x'], [1, 'b'], [1, 'a']]
countingSort([1.5]);                                       // throws TypeError
```

## Common mistakes
- Indexing `counts[x]` without subtracting `min`: negative numbers break it.
- Placing LEFT to right while decrementing end positions: equal keys come out reversed (unstable).
- Emitting values straight from the counts: fine for bare integers, but it loses the records attached to the keys.
- Using `Math.min(...xs)` on very large arrays: spreading hundreds of thousands of
  arguments can throw `RangeError`; a plain loop does not.

## How to run
`counting-sort.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/sorting/countingsort/counting-sort.js
```

## Related lessons
[radixsort](../radixsort/README.md) (one stable counting pass per digit) ·
[bucketsort](../bucketsort/README.md)
