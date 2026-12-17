# Binary search (R)

File: [`binary_search.R`](binary_search.R) · functions
`lower_bound(xs, target)`, `binary_search(xs, target)`,
`search_rotated(xs, target)`

## What it is
Find a value in a **sorted** vector by halving the search window at every
step. Three variants:
* `lower_bound`: the first position whose value is ≥ target (the insertion point).
* `binary_search`: the **leftmost** position of the target, or `-1`.
* `search_rotated`: search a sorted vector that was rotated (`4 5 6 7 0 1 2`).

## How it works
**lower_bound** keeps a half-open window `[lo, hi)` with the invariant
"everything before `lo` is < target, everything from `hi` on is ≥ target":
1. `lo = 0`, `hi = n`.
2. While `lo < hi`: `mid = lo + (hi - lo) %/% 2`; if `xs[mid] < target`
   then `lo = mid + 1` else `hi = mid`.
3. `lo` is the answer.

**binary_search** calls `lower_bound` and checks whether the value at that
position equals the target; that is why it returns the leftmost duplicate.

**search_rotated**: at every step one half of the window is in sorted order.
If the target lies in that sorted half, continue there, otherwise in the other half.

## Complexity
O(log n) time, O(1) extra space for all three.

## When to use it
Sorted data that you search more than once; finding insertion points;
counting values in a range (`lower_bound(hi) - lower_bound(lo)`).

## API
| Function | Returns |
|---|---|
| `lower_bound(sorted, target)` | insertion point in `[0, length(sorted)]` |
| `binary_search(sorted, target)` | leftmost 0-based index or `-1` |
| `search_rotated(rotated, target)` | 0-based index or `-1` (distinct values) |

## Usage
```r
source("load_all.R")
binary_search(c(1, 2, 2, 2, 3), 2)         # 1 (leftmost)
lower_bound(c(1, 3, 5), 4)                 # 2
search_rotated(c(4, 5, 6, 7, 0, 1, 2), 1)  # 5
```

## Common mistakes
* Returning whichever duplicate the midpoint hits instead of the leftmost one.
* Mixing window conventions (`while (lo <= hi)` with `hi <- mid`): an infinite loop.
* `(lo + hi) / 2` overflows in fixed-width languages; `lo + (hi - lo) %/% 2` is safe everywhere.
* Forgetting the `+ 1` when reading a 0-based position from an R vector.

## How to run
[`binary_search.R`](binary_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/binarysearch/binary_search.R
```
