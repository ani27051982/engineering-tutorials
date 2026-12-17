# Binary search on the answer (Go)

Package `tutorials/dsa/algorithms/searching/binarysearchonanswer`, files
`integer_sqrt.go`, `ship_within_days.go` and `min_eating_speed.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/binarysearchonanswer/demo
```

## What it is

Binary search does not need an array. If a yes/no predicate over candidate
answers flips **exactly once** (false, false, ..., true, true or the other
way round), you can binary search for the flip point. Three worked
examples: the integer square root (the largest `r` with `r*r <= n`), the
smallest ship capacity that delivers packages in time, and the slowest
eating speed that finishes in time.

## How it works (`IntSqrt`)

1. Reject `n < 0` with `ErrNegative`.
2. The answer lies in `[0, min(n, 3037000499)]`; the cap is
   `floor(sqrt(MaxInt64))`, so `mid*mid` never overflows.
3. While `lo < hi`: `mid = lo + (hi-lo+1)/2` (rounded **up**).
   If `mid*mid <= n`, the answer is at least `mid`: `lo = mid`.
   Otherwise it is below `mid`: `hi = mid - 1`.
4. Return `lo`.

## How it works (`ShipWithinDays`)

Packages ship **in order**; each day loads a contiguous run whose total is at
most the capacity.

1. Reject no packages (`ErrEmptyInput`), a weight `<= 0` or `days < 1`
   (`ErrNonPositive`).
2. The answer lies in `[max(weights), sum(weights)]`: a smaller ship cannot
   carry the heaviest package, and the total always fits in one day.
3. Feasibility of a capacity `c` is a greedy scan: load packages until the
   next one would exceed `c`, then start a new day. If `c` works, `c + 1`
   works too (monotone).
4. Binary search the first feasible `c`: `mid = lo + (hi-lo)/2`; feasible:
   `hi = mid`, else `lo = mid + 1`.

## How it works (`MinEatingSpeed`, "Koko eating bananas")

A pile of `p` bananas takes `ceil(p / k)` hours at speed `k`.

1. Reject no piles (`ErrEmptyInput`), a pile `<= 0` (`ErrNonPositive`) and
   `h < len(piles)` (`ErrNotEnoughHours`: every pile needs at least an hour).
2. The answer lies in `[1, max(piles)]`.
3. Hours needed only fall as `k` grows. Binary search the first `k` with
   `sum(ceil(p / k)) <= h`, computing the ceiling in integers as
   `(p-1)/k + 1`.

## Complexity

| Function | Time | Space |
|---|---|---|
| `IntSqrt` | O(log n) | O(1) |
| `ShipWithinDays` | O(n log(sum of weights)) | O(1) |
| `MinEatingSpeed` | O(n log(max pile)) | O(1) |

## When to use it

Whenever "is X enough?" is monotonic: the smallest ship capacity that
delivers all packages in D days, the minimum speed to finish in time, the
largest minimum distance between k items, square and k-th roots.

## API

```go
var ErrNegative, ErrEmptyInput, ErrNonPositive, ErrNotEnoughHours error
func IntSqrt(n int) (int, error)                         // floor(sqrt(n))
func ShipWithinDays(weights []int, days int) (int, error) // smallest capacity
func MinEatingSpeed(piles []int, h int) (int, error)      // smallest speed
```

## Usage

```go
r, _ := binarysearchonanswer.IntSqrt(99) // 9
c, _ := binarysearchonanswer.ShipWithinDays([]int{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 5) // 15
k, _ := binarysearchonanswer.MinEatingSpeed([]int{3, 6, 7, 11}, 8)                   // 4
```

## Common mistakes

* **Rounding `mid` down when the update is `lo = mid`**: with `lo = 3,
  hi = 4`, `mid` stays 3 forever.
* **Overflow in the predicate**: `mid*mid` overflows for large `mid` unless
  the range is capped (or the test is written as `mid <= n/mid`).
* **Using `math.Sqrt`** and truncating: float rounding gives wrong answers
  near perfect squares above 2^52.
* **Starting the capacity search at 1** instead of the heaviest package: the
  greedy check then "ships" a package heavier than the ship.
* **`math.Ceil(float64(p) / float64(k))`**: float rounding is wrong for huge
  piles; stay in integers.

## Related lessons

[Binary search](../binarysearch/README.md) (`LowerBound` is the same "first
true" search over indices), [ternary search](../ternarysearch/README.md).
