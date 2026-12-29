# Interpolation search (Go)

Package `tutorials/dsa/algorithms/searching/interpolationsearch`, file
`interpolation_search.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/interpolationsearch/demo
```

## What it is

Binary search always probes the middle. Interpolation search probes where
the target **should** be if the values were spread evenly, like opening a
dictionary near the end for a word starting with "w". On uniform data it
needs about `log log n` probes. Returns the **leftmost** index or `-1`.

## How it works

1. `lo = 0, hi = n - 1`.
2. While `lo <= hi` and `xs[lo] <= target <= xs[hi]`:
   * if `xs[hi] == xs[lo]`, the range is one repeated value (equal to the
     target): probe `pos = lo`, avoiding a division by zero;
   * else `pos = lo + (target - xs[lo]) * (hi - lo) / (xs[hi] - xs[lo])`;
   * hit: step left while `xs[pos-1] == target`, return `pos`;
   * `xs[pos] < target`: `lo = pos + 1`; otherwise `hi = pos - 1`.
3. Loop exit: `-1`.

The numerator is never negative and the denominator is positive inside the
loop, so integer division rounds down the same way in every language.

## Complexity

| Case | Probes |
|---|---|
| Uniformly spread values | O(log log n) expected |
| Skewed values (e.g. powers of two) | O(n) worst |
| Extra space | O(1) |

Stepping left over duplicates costs O(copies) after the hit.

## When to use it

* Large sorted arrays of roughly uniformly distributed numbers (ids,
  timestamps at a steady rate), especially when each probe is expensive
  (disk pages).
* Not for skewed data or non-numeric keys; binary search's O(log n) is a
  safer default.

## API

```go
func InterpolationSearch(xs []int, target int) int // leftmost index or -1
```

## Usage

```go
ids := []int{1000, 1010, 1020, 1030, 1040, 1050, 1060}
interpolationsearch.InterpolationSearch(ids, 1050) // 5
```

## Common mistakes

* **Division by zero** when `xs[lo] == xs[hi]` (an all-equal range).
* **Probing outside `[lo, hi]`**: happens if the loop does not check
  `xs[lo] <= target <= xs[hi]` first.
* **Overflow** of `(target - xs[lo]) * (hi - lo)`: easy in 32 bits, and in 64
  bits as soon as the values are spread wider than about 2^63 / n. The wrapped
  probe lands outside `[lo, hi]` or the loop never ends. This lesson uses a
  128-bit product (`bits.Mul64` and `bits.Div64`).
* **Returning the first hit** instead of the leftmost duplicate.

## Related lessons

[Binary search](../binarysearch/README.md), [jump search](../jumpsearch/README.md),
[exponential search](../exponentialsearch/README.md).
