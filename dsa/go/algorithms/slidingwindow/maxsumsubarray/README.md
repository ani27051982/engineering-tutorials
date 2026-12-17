# Maximum sum subarray of size k (Go)

Package `tutorials/dsa/algorithms/slidingwindow/maxsumsubarray`, file `max_sum_subarray.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/slidingwindow/maxsumsubarray/demo
```

## What it is

The largest sum of exactly `k` consecutive elements. For
`[2, 1, 5, 1, 3, 2]` and `k = 3` it is 9 (`5 + 1 + 3`).

## How it works

1. Check `1 <= k <= len(nums)`.
2. Sum the first `k` elements; that is the current window and the best so far.
3. For each next index `i`: `window += nums[i] - nums[i-k]` (one element
   enters, one leaves) and update the best.

## Complexity

| | Time | Space |
|---|---|---|
| recompute every window | O(n * k) | O(1) |
| `MaxSumSubarray` | O(n) | O(1) |

## When to use it

Moving averages, "best k-day period", any fixed-length window statistic
that can be updated in O(1) (sum, count, XOR). For a window *maximum* use a
monotonic deque; for the best subarray of *any* length use Kadane's
algorithm.

## API

```go
func MaxSumSubarray(nums []int, k int) (int, error) // ErrWindowOutOfRange
```

## Usage

```go
best, _ := maxsumsubarray.MaxSumSubarray([]int{2, 1, 5, 1, 3, 2}, 3) // 9
```

## Common mistakes

* **Starting the best at 0**: all-negative input then reports 0.
* **Off-by-one in the loop bound** that drops the last window.
* **Not validating k** (k = 0 or k > n).

## Related lessons

* [Longest substring without repeats](../longestsubstringwithoutrepeats/README.md):
  a variable-size window.
* [Two pointers](../../twopointers/README.md)
