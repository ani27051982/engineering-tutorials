# Binary search on the answer

Instead of searching an array, binary search over the **range of possible
answers**, using a yes/no predicate that flips exactly once (false ... false
true ... true, or the reverse). Three worked examples: the integer square root,
the minimum ship capacity, and Koko's minimum eating speed.

| File | API | Answer range | Predicate |
|---|---|---|---|
| [`integer-sqrt.js`](integer-sqrt.js) | `integerSqrt(n)` → `floor(sqrt(n))` | `[0, min(n, 94906266) + 1)` | `k * k <= n` (last true) |
| [`ship-within-days.js`](ship-within-days.js) | `shipWithinDays(weights, days)` → minimum capacity | `[max(weights), sum(weights)]` | greedy day count `<= days` (first true) |
| [`min-eating-speed.js`](min-eating-speed.js) | `minEatingSpeed(piles, h)` → minimum speed | `[1, max(piles)]` | `sum(ceil(p / k)) <= h` (first true) |

## How it works
1. Write the **predicate** and check it is monotone in the candidate answer
   (a bigger ship never needs more days; a faster Koko never needs more hours).
2. Pick a range that surely contains the answer. For the ship: below the heaviest
   package nothing can work; the total weight ships everything in one day.
3. Run the `lo < hi` loop: `mid = floor((lo + hi) / 2)`; if `pred(mid)` holds, the
   answer is `<= mid` (`hi = mid`), else it is `> mid` (`lo = mid + 1`). Stop at `lo === hi`.
4. **integerSqrt** searches the first k with `k * k > n` and returns k - 1; its upper bound is
   capped at `floor(sqrt(2^53 - 1)) + 2` so every `mid * mid` stays an exact integer.
5. The ship predicate is a greedy scan: load packages in order until the next one
   would overflow, then start a new day. Koko's is `sum(floor((p + k - 1) / k))`.

## Complexity
| Function | Time | Space |
|---|---|---|
| `integerSqrt` | O(log n) | O(1) |
| `shipWithinDays` | O(n log(sum of weights)) | O(1) |
| `minEatingSpeed` | O(n log(max pile)) | O(1) |

## When to use it
- "Find the smallest x such that ..." or "the largest x such that ..." when the
  predicate is monotonic: minimum capacity, smallest feasible speed, maximum minimum distance.
- When the answer is a number in a known range but there is no array to search.
- Not when the predicate is not monotone (then you need a different idea, e.g. DP or ternary search).

## Usage
```js
import { integerSqrt, shipWithinDays, minEatingSpeed } from './index.js';

integerSqrt(17);                                  // 4
integerSqrt(Number.MAX_SAFE_INTEGER);             // 94906265
shipWithinDays([1, 2, 3, 4, 5, 6, 7, 8, 9, 10], 5); // 15
minEatingSpeed([3, 6, 7, 11], 8);                 // 4
minEatingSpeed([3, 3], 1);                        // throws RangeError (one hour per pile at least)
```

## Common mistakes
- A predicate that is not monotonic: binary search silently returns garbage.
- Starting the ship search at 1 instead of `max(weights)`: a capacity below the heaviest
  package "ships" it on no day at all, and the greedy count lies.
- Floating `Math.ceil(p / k)` instead of integer `(p + k - 1) / k`: rounding errors on huge piles.
- `Math.floor(Math.sqrt(n))` looks equivalent but can be off by one for large `n`.
- Letting `mid * mid` exceed 2^53: the comparison becomes inexact.
- Off-by-one between "first true" and "last true"; decide which one you search for first.

## How to run
`integer-sqrt.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.
The same demo also exercises `shipWithinDays` and `minEatingSpeed`.

```bash
cd dsa/nodejs
node algorithms/searching/binarysearchonanswer/integer-sqrt.js
```

## Related lessons
[binarysearch](../binarysearch/README.md) (`lowerBound` is the same loop over an array) ·
[ternarysearch](../ternarysearch/README.md)
