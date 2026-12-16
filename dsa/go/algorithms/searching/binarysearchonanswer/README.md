# Binary search on the answer (Go)

Package `tutorials/dsa/algorithms/searching/binarysearchonanswer`, file
`integer_sqrt.go`.

## What it is

Binary search does not need an array. If a yes/no predicate over candidate
answers flips **exactly once** (false, false, ..., true, true or the other
way round), you can binary search for the flip point. The worked example is
the integer square root: the largest `r` with `r*r <= n`.

## How it works (`IntSqrt`)

1. Reject `n < 0` with `ErrNegative`.
2. The answer lies in `[0, min(n, 3037000499)]`; the cap is
   `floor(sqrt(MaxInt64))`, so `mid*mid` never overflows.
3. While `lo < hi`: `mid = lo + (hi-lo+1)/2` (rounded **up**).
   If `mid*mid <= n`, the answer is at least `mid`: `lo = mid`.
   Otherwise it is below `mid`: `hi = mid - 1`.
4. Return `lo`.

## Complexity

O(log n) time, O(1) space.

## When to use it

Whenever "is X enough?" is monotonic: the smallest ship capacity that
delivers all packages in D days, the minimum speed to finish in time, the
largest minimum distance between k items, square and k-th roots.

## API

```go
var ErrNegative error
func IntSqrt(n int) (int, error) // floor(sqrt(n))
```

## Usage

```go
r, _ := binarysearchonanswer.IntSqrt(99) // 9
```

## Common mistakes

* **Rounding `mid` down when the update is `lo = mid`**: with `lo = 3,
  hi = 4`, `mid` stays 3 forever.
* **Overflow in the predicate**: `mid*mid` overflows for large `mid` unless
  the range is capped (or the test is written as `mid <= n/mid`).
* **Using `math.Sqrt`** and truncating: float rounding gives wrong answers
  near perfect squares above 2^52.
