# Maximum sum subarray of size k (R)

File: [`max_sum_subarray.R`](max_sum_subarray.R) · function `max_sum_subarray(nums, k)`

## What it is
The largest sum of exactly `k` consecutive elements. Negative numbers are
allowed.

## How it works
1. Sum the first window `nums[1..k]`; that is also the best so far.
2. Slide right one step at a time: add the element that enters, subtract the
   element that leaves (`window += x[right] - x[right - k]`).
3. Keep the maximum. There are `n - k + 1` windows; the loop must reach the last.

## Complexity
| | Time | Space |
|---|---|---|
| `max_sum_subarray` | O(n) | O(1) |
| recompute every window | O(n·k) | O(1) |

## When to use it
Moving sums and averages (sales per 7 days, sensor smoothing), the best block
of fixed length in a time series, rate limits over a fixed window.

## When not to
If the length is free (any contiguous subarray), use Kadane's algorithm. For
windows of variable length with a condition, use a two-pointer window (see
the other lessons here). In R, `stats::filter()` or `cumsum` differences are
vectorised alternatives.

## API
`max_sum_subarray(nums, k)`: the best window sum. `tutorial_value_error`
when `k` is not a whole number in `1..length(nums)` (so empty input fails).

## Usage
```r
source("load_all.R")
max_sum_subarray(c(2, 1, 5, 1, 3, 2), 3)            # 9
max_sum_subarray(c(-8, -3, -6, -2, -5, -4), 2)      # -7
```

## Common mistakes
* Starting the best at 0: an all-negative input then returns 0.
* An off-by-one that drops the last window.

## How to run
[`max_sum_subarray.R`](max_sum_subarray.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/slidingwindow/maxsumsubarray/max_sum_subarray.R
```

## Related lessons
* [longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md), [minimumwindowsubstring](../minimumwindowsubstring/README.md): variable-size windows.
* [twopointers](../../twopointers/README.md): the same two-index idea.
