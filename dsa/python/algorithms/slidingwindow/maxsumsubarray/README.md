# Maximum sum of a fixed-size window

## What it is
The largest sum of exactly `k` consecutive elements. For `[2, 1, 5, 1, 3, 2]` and `k = 3`
the windows sum to 8, 7, 9, 6, so the answer is 9. Negative numbers are allowed.

```python
max_sum_subarray(nums: Sequence[int], k: int) -> int
```

Raises `ValueError` if `k < 1` or `k > len(nums)` (so `[]` always raises).

## How it works
1. `window` = sum of the first `k` elements; `best = window`.
2. For each `right` from `k` to `n - 1`: the window gains `nums[right]` and loses
   `nums[right - k]`, so `window += nums[right] - nums[right - k]`; update `best`.
3. Return `best`.

```
[2, 1, 5, 1, 3, 2]
 └─────┘            8
    └─────┘         8 - 2 + 1 = 7
       └─────┘      7 - 1 + 3 = 9   <- best
          └─────┘   9 - 5 + 2 = 6
```

## Complexity
O(n) time, O(1) extra space. Re-summing each window is O(n · k).

## When to use it
* Moving averages, rolling totals, "best k-day period" in time series.
* Any fixed-size window whose summary can be updated in O(1) when one element enters
  and one leaves (sum, count, a frequency table).
* For the best window of *any* length, use Kadane's algorithm instead.
* For a rolling max/min, use a monotonic deque (a sum update is not enough).

## Usage
```python
from algorithms.slidingwindow.maxsumsubarray import max_sum_subarray

assert max_sum_subarray([2, 1, 5, 1, 3, 2], 3) == 9
assert max_sum_subarray([-8, -7, -9], 1) == -7
```

## Common mistakes
* Starting `best` at 0: an all-negative input then wrongly returns 0.
* Off-by-one in the loop bound so the last window is never considered.
* Accepting `k > len(nums)` and returning the sum of a shorter window.

## How to run
Run the demo in `main()` at the end of `max_sum_subarray.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.slidingwindow.maxsumsubarray.max_sum_subarray
```

## Related lessons
[Longest substring without repeats](../longestsubstringwithoutrepeats/README.md) and
[minimum window substring](../minimumwindowsubstring/README.md) (variable-size windows),
[two pointers](../../twopointers/README.md).
