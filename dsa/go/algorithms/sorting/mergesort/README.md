# Merge sort (Go)

Package `tutorials/dsa/algorithms/sorting/mergesort`, files `merge_sort.go` and `merge_sort_func.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/mergesort/demo
```

## What it is

A divide-and-conquer sort: split the slice in half, sort each half, then
merge the two sorted halves into one. It returns a **new** slice and never
modifies its input.

## How it works

1. A slice of length 0 or 1 is already sorted: return a copy.
2. Otherwise split at `mid = len/2`.
3. Recursively merge-sort `xs[:mid]` and `xs[mid:]`.
4. Merge: keep one index into each sorted half; repeatedly append the smaller
   front element (the **left** one on ties), then append whatever is left.

## Complexity

| Case | Time | Space |
|---|---|---|
| Best, average, worst | O(n log n) | O(n) for merging, O(log n) recursion depth |

log2(n) levels of splitting, and each level merges n elements in total.
Stable: yes.

## When to use it

* You need a **guaranteed** O(n log n), or **stability** (sorting records by
  a second key after a first one).
* Linked lists and external sorting (data on disk): merging only needs
  sequential access.
* Counting inversions (see the `divideandconquer` category).

## API

```go
func MergeSort[T cmp.Ordered](xs []T) []T                       // new slice, never nil
func MergeSortFunc[T any](xs []T, compare func(a, b T) int) []T // stable, by comparator
```

`MergeSortFunc` (file `merge_sort_func.go`) sorts any element type by a
`slices.SortFunc`-style comparator; it takes from the left half on ties, so
records with equal keys keep their input order.

## Usage

```go
mergesort.MergeSort([]int{42, 7, 19, 7, -3})   // [-3 7 7 19 42]
mergesort.MergeSort([]string{"pear", "fig"}) // [fig pear]
```

## Common mistakes

* **`<` instead of `<=` in the merge**: the result is still sorted but no
  longer stable.
* **Forgetting to append the leftovers** of one half after the loop.
* **Allocating a new buffer at every level for tiny slices**: fine for a
  lesson, but production versions reuse one buffer or switch to insertion
  sort below a cutoff.
