# Jump search

Search a sorted array by jumping ahead in blocks of `sqrt(n)` elements, then
scanning the one block that can hold the target. Fewer jumps backward than
binary search, which mattered on tapes and still matters on linked or
sequential storage where moving backwards is expensive.

File: [`jump-search.js`](jump-search.js) · API: `jumpSearch(sorted, target)` → leftmost index or -1

## How it works
1. `step = floor(sqrt(n))`, computed with the integer square root (exact for every length, at least 1).
2. `prev = 0, end = step`. While `end < n` and the block's LAST element `sorted[end - 1] < target`:
   `prev = end, end += step`. Every skipped block lies entirely below the target.
3. Scan `prev .. min(end, n) - 1` left to right: return the first index equal to
   the target; return -1 at the first element greater than it.

```
sorted = [1, 3, 5, 7, 9, 11, 13, 15, 17]   n = 9, step = 3, target 13
blocks [1 3 5] [7 9 11] [13 15 17]: 5 < 13 jump, 11 < 13 jump, end = 9 stop
scan from index 6: 13 found → 6
```

## Complexity
| Time | Space | Notes |
|---|---|---|
| O(sqrt n) | O(1) | n / step jumps plus at most step scans; step = sqrt(n) minimises the sum |

## When to use it
- Sequential-access storage where jumping forward is cheap and going back is not.
- Otherwise binary search (O(log n)) is strictly better on arrays.

## Usage
```js
import { jumpSearch } from './jump-search.js';

jumpSearch([1, 3, 5, 7, 9, 11, 13, 15, 17], 13);  // 6
jumpSearch([2, 2, 2, 2, 2], 2);                   // 0 (leftmost)
jumpSearch([1, 3, 5], 4);                         // -1
```

## Common mistakes
- Jumping while `sorted[end] < target` (the next block's FIRST element): with duplicates that
  straddle a block boundary you skip past the leftmost copy.
- Using `Math.floor(Math.sqrt(n))` without thinking: fine here, but it is a float operation; the
  lesson uses the integer square root so the step is exact in every language.
- Forgetting `min(end, n)` in the scan: reads past the end of the array.

## How to run
`jump-search.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/searching/jumpsearch/jump-search.js
```

## Related lessons
[binarysearch](../binarysearch/README.md) · [exponentialsearch](../exponentialsearch/README.md) ·
[linearsearch](../linearsearch/README.md) · [binarysearchonanswer](../binarysearchonanswer/README.md) (`integerSqrt`)
