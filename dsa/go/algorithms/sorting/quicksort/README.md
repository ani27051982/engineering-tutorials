# Quick sort (Go)

Package `tutorials/dsa/algorithms/sorting/quicksort`, file `quick_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/quicksort/demo
```

## What it is

Pick a pivot, partition the slice into "less than", "equal to" and "greater
than" the pivot, then sort the outer parts. This version returns a **new**
slice and sorts the copy in place.

## How it works

1. Copy the input.
2. Pivot = median of the first, middle and last elements (median-of-three).
3. Three-way partition (Dijkstra's Dutch national flag): one pass leaves
   `< pivot | == pivot | > pivot`.
4. Recurse into the **smaller** of the two outer parts and loop on the larger
   one. The equal middle part is already in place.
5. Stop when the range has fewer than two elements.

## Complexity

| Case | Time | Stack depth |
|---|---|---|
| Best (all keys equal) | O(n) | O(1) |
| Average | O(n log n) | O(log n) |
| Worst (very unlikely with median-of-three) | O(n^2) | O(log n) thanks to step 4 |

Extra space: O(log n) stack besides the output copy. Stable: no.

## When to use it

* General-purpose in-memory sorting; it is usually the fastest comparison
  sort in practice (cache-friendly, few moves).
* Go's own `slices.Sort` is pdqsort, a hardened quick sort.
* Avoid when you need stability or a hard worst-case bound (use merge sort or
  heap sort).

## API

```go
func QuickSort[T cmp.Ordered](xs []T) []T // new slice, never nil
```

## Usage

```go
scores := []int{42, 7, 19, 7, -3}
quicksort.QuickSort(scores) // [-3 7 7 19 42]; scores is unchanged
```

## Common mistakes

* **First- or last-element pivot.** Sorted input then splits into sizes
  0 and n-1: O(n^2) time and O(n) recursion depth (a stack overflow in most
  languages). The regression suite times 10,000 sorted elements.
* **Two-way partitioning with many equal keys**: all equal keys land on one
  side, again O(n^2). Three-way partitioning groups them in the middle.
* **Recursing on both sides**: recursing only on the smaller part bounds the
  depth by log2(n); a unit test measures it.
* **Advancing `i` after swapping with `gt`**: the swapped-in element has not
  been examined yet.
