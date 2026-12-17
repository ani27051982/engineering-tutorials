# Binary search (Go)

Package `tutorials/dsa/algorithms/searching/binarysearch`, file `binary_search.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/binarysearch/demo
```

## What it is

On a **sorted** slice, compare the target with the middle element and throw
away the half that cannot contain it. Three functions:

* `LowerBound`: the first index whose value is `>= target` (the insertion
  point that keeps the slice sorted). The other two are built on it.
* `BinarySearch`: the **leftmost** index of the target, or -1.
* `SearchRotated` (worked example): search a sorted slice of distinct values
  that was rotated, like `[4 5 6 7 0 1 2]`.

## How it works

`LowerBound` keeps a half-open range `[lo, hi)` with the invariant
"everything left of `lo` is `< target`, everything from `hi` on is
`>= target`":

1. `lo, hi = 0, len(xs)`.
2. While `lo < hi`: `mid = lo + (hi-lo)/2`. If `xs[mid] < target`, set
   `lo = mid + 1`; otherwise `hi = mid`.
3. `lo == hi` is the answer.

`BinarySearch` returns `LowerBound` if that index holds the target, else -1.
Because `LowerBound` keeps going left past equal elements, the index is the
leftmost one.

`SearchRotated`: at each step at least one half of `[lo, hi]` is sorted.
If the target lies within that sorted half's range, keep it; otherwise keep
the other half.

## Complexity

| Function | Time | Space |
|---|---|---|
| `LowerBound`, `BinarySearch`, `SearchRotated` | O(log n) | O(1) |

## When to use it

* Repeated lookups in sorted data, insertion points, range counts
  (`LowerBound(hi) - LowerBound(lo)` values in `[lo, hi)`).
* Real Go code: `slices.BinarySearch` (also leftmost) and `sort.Search`.
* When the "array" is a range of possible answers, see
  `../binarysearchonanswer`.

## API

```go
func LowerBound[T cmp.Ordered](xs []T, target T) int     // in [0, len(xs)]
func BinarySearch[T cmp.Ordered](xs []T, target T) int   // leftmost index or -1
func SearchRotated[T cmp.Ordered](xs []T, target T) int  // distinct values; -1 if absent
```

## Usage

```go
sorted := []int{10, 20, 20, 20, 30}
binarysearch.BinarySearch(sorted, 20) // 1, the leftmost 20
binarysearch.LowerBound(sorted, 25)   // 4, where 25 would go
binarysearch.SearchRotated([]int{4, 5, 6, 7, 0, 1, 2}, 0) // 4
```

## Common mistakes

* **Returning the first match found** instead of the leftmost one when there
  are duplicates (a named regression test guards this).
* **`mid := (lo + hi) / 2` overflow**: harmless for Go slice indices but a
  real bug with 32-bit ints; `lo + (hi-lo)/2` is always safe.
* **Infinite loops** from mixing inclusive and half-open ranges. Pick one
  convention and keep its invariant.
* **Binary searching unsorted data**: the result is meaningless.
* **Duplicates in `SearchRotated`**: with `[1 1 1 0 1]` you cannot tell
  which half is sorted, and the worst case becomes O(n).
