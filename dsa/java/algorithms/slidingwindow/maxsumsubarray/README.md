# Maximum sum of a window of size k (`MaxSumSubarray`)

The largest sum of exactly `k` consecutive elements. The simplest **fixed-size sliding window**.

## How it works
1. Sum the first `k` values; that is the current window and the best so far.
2. Slide one step at a time: add the entering value `nums[i]`, subtract the leaving value
   `nums[i - k]`, and update the best.
3. The loop runs up to `i = n - 1` inclusive, so all `n - k + 1` windows are seen.

`[2, 1, 5, 1, 3, 2]`, `k = 3`: windows 8, 7, **9**, 6 → 9.

## Complexity
| Time | Space |
|---|---|
| O(n) (instead of O(n · k) re-summing) | O(1) |

## When to use it
- Moving averages, rate limits per time bucket, "best k consecutive days".
- For the best sum over windows of **any** length use Kadane's algorithm; for many arbitrary
  range sums use prefix sums or a [Fenwick tree](../../../datastructures/rangequery/README.md).

## Usage
```java
import algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray;

MaxSumSubarray.maxSumSubarray(new int[] {2, 1, 5, 1, 3, 2}, 3); // 9
MaxSumSubarray.maxSumSubarray(new int[] {-8, -7, -9}, 1);       // -7
```
`k < 1` or `k > n` (so any `k` on an empty array) throws `IllegalArgumentException`.

## Common mistakes
- Starting the best at 0 (wrong when every window is negative).
- Off by one in the loop bound, dropping the last window.
- Recomputing each window from scratch.

## How to run
`MaxSumSubarray` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray
# or, without make:
mvn -q compile && java -cp target/classes algorithms.slidingwindow.maxsumsubarray.MaxSumSubarray
```

## Related lessons
- [longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md) and
  [minimumwindowsubstring](../minimumwindowsubstring/README.md): windows that grow and shrink.
