# Insertion sort (Go)

Package `tutorials/dsa/algorithms/sorting/insertionsort`, files `insertion_sort.go` and `insertion_sort_func.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/insertionsort/demo
```

## What it is

The way most people sort a hand of cards: keep the left part sorted and
insert each new element into its place in that sorted part. Like every sort
in this repo, `InsertionSort` returns a **new** slice and never modifies its
input.

## How it works

1. Copy the input. Treat `out[:1]` as a sorted prefix (one element is sorted).
2. For `i = 1, 2, ...`: remember `x = out[i]`.
3. Walk left from `i-1` while the element is **greater** than `x`, shifting
   each one a step right.
4. Drop `x` into the gap. Now `out[:i+1]` is sorted.
5. When `i` reaches the end, the whole slice is sorted.

## Complexity

| Case | Time | Why |
|---|---|---|
| Best (sorted input) | O(n) | the inner loop never runs |
| Average / worst (reversed) | O(n^2) | each element shifts past all earlier ones |
| Extra space | O(1) | besides the output copy |

Stable: yes (equal elements keep their order).

## When to use it

* Tiny inputs (a few dozen elements): low overhead beats O(n log n) sorts.
  Real-world hybrid sorts (Timsort, pdqsort in Go's `slices.Sort`) switch to
  insertion sort for short runs.
* Nearly sorted data, or data that arrives one item at a time.
* Not for large random inputs.

## API

```go
func InsertionSort[T cmp.Ordered](xs []T) []T                       // new slice, never nil
func InsertionSortFunc[T any](xs []T, compare func(a, b T) int) []T // stable, by comparator
```

`InsertionSortFunc` (file `insertion_sort_func.go`) sorts any element type by a
`slices.SortFunc`-style comparator, for example records by one field with
`func(a, b rec) int { return cmp.Compare(a.key, b.key) }`. Equal keys keep
their input order.

## Usage

```go
readings := []int{1, 2, 4, 3, 5}
insertionsort.InsertionSort(readings) // [1 2 3 4 5]; readings is unchanged
```

## Common mistakes

* **`>=` instead of `>`** in the inner loop: still sorted, but no longer
  stable, and it does extra shifts on equal keys.
* **Swapping instead of shifting**: correct but does three writes per step
  instead of one.
* **Forgetting the `j >= 0` bound** and reading before the start of the slice.
