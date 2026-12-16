# Sorting (Go)

Package `tutorials/dsa/algorithms/sorting`, file `sorting.go`.

## What it is

Five ways to put a slice in ascending order. Every function **returns a new
slice and never modifies its input**, the contract shared by all six
languages in the repo.

* **Insertion sort**: grow a sorted prefix, sliding each new element left.
* **Merge sort**: split in half, sort both halves, merge them.
* **Quick sort**: partition around a pivot, sort the parts. Uses a
  median-of-three pivot, three-way partitioning and recursion on the smaller
  side only.
* **Heap sort**: build a max-heap, then repeatedly move the max to the end.
* **Counting sort**: count occurrences of each value (ints only, no
  comparisons).

## When to use which

| Situation | Pick |
|---|---|
| Tiny or nearly sorted input | insertion sort |
| Need stability or guaranteed O(n log n) | merge sort |
| General purpose, in memory | quick sort (what most standard libraries build on) |
| O(n log n) worst case with O(1) extra space | heap sort |
| Integers from a small range | counting sort |
| Real Go code | `slices.Sort` / `slices.SortFunc` (pattern-defeating quicksort) |

## Complexity

| Algorithm | Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|---|
| InsertionSort | O(n) | O(n^2) | O(n^2) | O(1) | yes |
| MergeSort | O(n log n) | O(n log n) | O(n log n) | O(n) | yes |
| QuickSort | O(n log n) | O(n log n) | O(n^2), very unlikely | O(log n) stack | no |
| HeapSort | O(n log n) | O(n log n) | O(n log n) | O(1) | no |
| CountingSort | O(n + k) | O(n + k) | O(n + k) | O(n + k) | yes |

(Extra space excludes the output copy; `k` = max - min + 1.)

## API

```go
func InsertionSort[T cmp.Ordered](xs []T) []T
func MergeSort[T cmp.Ordered](xs []T) []T
func QuickSort[T cmp.Ordered](xs []T) []T
func HeapSort[T cmp.Ordered](xs []T) []T
func CountingSort(xs []int) []int
```

All results are non-nil, even for a nil or empty input.

## Usage

```go
scores := []int{42, 7, 19, 7, -3}
fmt.Println(sorting.QuickSort(scores)) // [-3 7 7 19 42]
fmt.Println(scores)                    // [42 7 19 7 -3], unchanged
fmt.Println(sorting.MergeSort([]string{"pear", "fig"})) // generics: [fig pear]
```

## Common mistakes

* **First- or last-element pivot.** Sorted input then splits into sizes
  0 and n-1: O(n^2) time and O(n) recursion depth (a stack overflow in most
  languages). Median-of-three fixes sorted and reverse-sorted input.
* **Two-way partitioning with many equal keys.** All equal keys land on one
  side, again O(n^2). Three-way partitioning groups them in the middle.
* **Recursing on both sides.** Recursing only on the smaller part and looping
  on the larger one bounds the depth by log2(n). A unit test measures the
  depth and the regression suite times 10,000 sorted elements.
* **`<` instead of `<=` in merge**: the result is still sorted but no longer
  stable.
* **Sorting the caller's slice in place** behind an API that promises a new
  slice.
