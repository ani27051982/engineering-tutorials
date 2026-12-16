# Searching (Go)

Package `tutorials/dsa/algorithms/searching`, file `searching.go`.

## What it is

* **Linear search**: check every element. Works on any slice.
* **Binary search**: on a sorted slice, compare with the middle and discard
  half of the range each step. Returns the **leftmost** index of the target.
* **Lower bound**: the first index whose value is `>= target`, that is where
  the target would be inserted to keep the slice sorted. Binary search is
  built on it.
* **Search in a rotated sorted slice** (worked example): `[4 5 6 7 0 1 2]`.
  At each step one half is sorted, and that half tells you where to go.
* **Integer square root** (worked example of *binary search on the answer*):
  search for the largest `r` with `r*r <= n`.

## When to use it

* Linear search for small or unsorted data, or a single lookup.
* Binary search / lower bound for repeated lookups in sorted data, finding
  insertion points, range counts (`LowerBound(hi) - LowerBound(lo)`).
* Binary search on the answer whenever a yes/no predicate flips exactly once
  over a range of candidate answers (capacity planning, "minimum speed to
  finish in time", square roots).
* Real Go code: `slices.BinarySearch` and `sort.Search`.

## Complexity

| Function | Time | Space |
|---|---|---|
| `LinearSearch` | O(n) | O(1) |
| `BinarySearch`, `LowerBound`, `SearchRotated` | O(log n) | O(1) |
| `IntSqrt` | O(log n) | O(1) |

## API

```go
func LinearSearch[T comparable](xs []T, target T) int       // -1 if absent
func BinarySearch[T cmp.Ordered](xs []T, target T) int      // leftmost index or -1
func LowerBound[T cmp.Ordered](xs []T, target T) int        // in [0, len(xs)]
func SearchRotated[T cmp.Ordered](xs []T, target T) int     // distinct values; -1 if absent
func IntSqrt(n int) (int, error)                            // ErrNegative for n < 0
```

## Usage

```go
sorted := []int{10, 20, 20, 20, 30}
searching.BinarySearch(sorted, 20) // 1, the leftmost 20
searching.LowerBound(sorted, 25)   // 4, where 25 would go
r, _ := searching.IntSqrt(99)      // 9
```

## Common mistakes

* **Returning the first match found** instead of the leftmost one when there
  are duplicates.
* **`mid := (lo + hi) / 2` overflow.** Harmless for slice indices in Go, but
  a real bug with 32-bit ints or when searching over large answer ranges;
  `lo + (hi-lo)/2` is always safe.
* **Infinite loops** from mixing inclusive and half-open ranges. Pick one
  convention (here `[lo, hi)` for `LowerBound`) and keep its invariant.
* **Rounding down when the update is `lo = mid`**: the range stops shrinking.
  `IntSqrt` rounds `mid` up for that reason.
* **Binary searching unsorted data**: the result is meaningless, and checking
  sortedness first would cost O(n).
