# Three sum

Find every distinct triplet of values from three different positions whose sum equals a
target (the classic version uses target 0).

File: [`three-sum.js`](three-sum.js) · API: `threeSum(nums, target)` → `[[a, b, c], ...]`

## How it works
1. Sort a copy of the numbers.
2. For each index `i` (the smallest value of the triplet), skip it if `a[i] === a[i - 1]`:
   that value already produced all its triplets.
3. Run [pair sum](../pairsum/README.md) on the rest: `lo = i + 1`, `hi = n - 1`.
   - sum too small → `lo += 1`; too big → `hi -= 1`;
   - a hit → record `[a[i], a[lo], a[hi]]`, then move `lo` past every copy of `a[lo]` and
     decrement `hi`, so the same triplet is not found again.
4. Triplets come out ascending inside and in lexicographic order overall.

Example: `[-1, 0, 1, 2, -1, -4]`, target 0 → sorted `[-4, -1, -1, 0, 1, 2]` →
`[[-1, -1, 2], [-1, 0, 1]]`.

## Complexity
| | time | space |
|---|---|---|
| sort + two pointers | O(n^2) | O(n) for the sorted copy |
| brute force over triples | O(n^3) | O(1) |

## When to use it
- "Find k numbers with sum S" for k = 3 (k-sum generalises by recursion down to pair sum,
  O(n^(k-1))).
- Closest three-sum, counting triplets below a target: the same skeleton with a different update.

## Usage
```js
import { threeSum } from './three-sum.js';

threeSum([-1, 0, 1, 2, -1, -4], 0);   // [[-1, -1, 2], [-1, 0, 1]]
threeSum([1, 2, 3, 4], 9);            // [[2, 3, 4]]
threeSum([0, 0], 0);                  // []
```

## Common mistakes
- No duplicate skipping: `[0, 0, 0, 0]` reports `[0, 0, 0]` several times.
- Skipping duplicates with `a[i] === a[i + 1]`: drops valid triplets like `[-1, -1, 2]`.
- Hard-coding target 0.
- Sorting the caller's array in place.

## How to run
`three-sum.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/twopointers/threesum/three-sum.js
```

## Related lessons
[pairsum](../pairsum/README.md), [removeduplicates](../removeduplicates/README.md).
