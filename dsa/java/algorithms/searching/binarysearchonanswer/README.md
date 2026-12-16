# Binary search on the answer (`BinarySearchOnAnswer`)

Binary search does not need a sorted array: it needs a yes/no **predicate** that flips exactly
once over a range of candidate answers (`true, true, ..., true, false, ..., false`). Then binary
search finds the last `true` in O(log range) evaluations.

Worked example: `integerSquareRoot(n)` = `floor(sqrt(n))`, the largest `x` with `x * x <= n`.

## How it works
1. Candidate answers are `0 .. min(n, 3_037_000_499)`; the upper bound is `floor(sqrt(Long.MAX_VALUE))`,
   so `mid * mid` can never overflow a `long`.
2. Invariant: `lo` satisfies the predicate, everything above `hi` does not.
3. `mid = lo + (hi - lo + 1) / 2` (rounded **up**). If `mid * mid <= n`, the answer is at least
   `mid`: `lo = mid`; otherwise `hi = mid - 1`.
4. When `lo == hi`, that value is the answer.

## Complexity
| Time | Space |
|---|---|
| O(log n) | O(1) |

## When to use it
- "Find the smallest/largest value such that ..." problems: minimum capacity to ship packages in
  D days, minimum eating speed, maximum distance between placed items, integer roots.
- Whenever checking a candidate answer is easy but constructing the answer directly is hard.
- Exact integer answers where floating point (`(long) Math.sqrt(n)`) can round the wrong way for
  large `n`.

## Usage
```java
import algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer;

BinarySearchOnAnswer.integerSquareRoot(1023);           // 31
BinarySearchOnAnswer.integerSquareRoot(Long.MAX_VALUE); // 3037000499
```
A negative argument throws `IllegalArgumentException`.

## Common mistakes
- Rounding `mid` **down** while doing `lo = mid`: when `hi = lo + 1` the loop never progresses.
- Letting `mid * mid` overflow for large inputs; cap the upper bound first.
- Using a predicate that is not monotonic: binary search then returns an arbitrary flip point.
