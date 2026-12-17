# Ternary search (Go)

Package `tutorials/dsa/algorithms/searching/ternarysearch`, file
`ternary_search.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/ternarysearch/demo
```

## What it is

Finds the **maximum of a strictly unimodal** slice (strictly rising, then
strictly falling) in O(log n) by repeatedly throwing away the third of the
range that cannot contain the peak. The same idea finds the maximum or
minimum of a unimodal function over real numbers.

## How it works

1. Empty slice: `ErrEmpty`. Otherwise `lo = 0, hi = n - 1`.
2. While the range has more than three elements:
   * `m1 = lo + (hi - lo)/3`, `m2 = hi - (hi - lo)/3`;
   * `xs[m1] < xs[m2]`: `m1` is on the rising side, the peak is right of it:
     `lo = m1 + 1`;
   * otherwise `m2` is on the falling side (or the two straddle the peak with
     equal values): `hi = m2 - 1`.
3. Scan the last `<= 3` elements and return the first index of the largest.

## Complexity

| | Cost |
|---|---|
| Time | O(log n) comparisons (each step keeps 2/3 of the range) |
| Extra space | O(1) |

## When to use it

* Peak of a unimodal array, or optimum of a unimodal function (cost curves,
  "best launch angle"), when you cannot use a derivative.
* For a discrete array, binary search on the slope (`xs[mid] < xs[mid+1]`)
  needs fewer comparisons; ternary search is the more general pattern.
* Not with plateaus: equal neighbours away from the peak make the comparison
  uninformative.

## API

```go
var ErrEmpty error
func TernarySearch[T cmp.Ordered](xs []T) (int, error) // index of the maximum
```

## Usage

```go
hour, err := ternarysearch.TernarySearch([]int{3, 9, 20, 41, 66, 58, 30, 12}) // 4, nil
```

## Common mistakes

* **Plateaus**: `[0,0,0,0,0,0,0,9,0]` returns 0, because the third-points
  compare equal and the peak gets discarded. The precondition is "strictly"
  unimodal for a reason.
* **Looping until `lo == hi`** with `lo = m1` / `hi = m2` updates: for tiny
  ranges `m1` and `m2` stop moving and the loop never ends; finish with a
  linear scan of the last few elements instead.
* **Using it on a sorted slice to find a value**: that is binary search's job.

## Related lessons

[Binary search](../binarysearch/README.md),
[binary search on the answer](../binarysearchonanswer/README.md).
