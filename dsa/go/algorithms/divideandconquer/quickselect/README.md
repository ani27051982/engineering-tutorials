# Quickselect (Go)

Package `tutorials/dsa/algorithms/divideandconquer/quickselect`, file `quickselect.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/divideandconquer/quickselect/demo
```

## What it is

Find the k-th smallest value (k is **1-based**: k = 1 is the minimum)
without sorting everything. Duplicates count separately, so the answer is
always `sorted(items)[k-1]`.

## How it works

1. Copy the input. Search range `[lo, hi]` = whole slice, target index `k-1`.
2. Partition the range around its last element (Lomuto): every value smaller
   than the pivot moves to the front; the pivot is swapped into position
   `store`, its final sorted position.
3. If `store == k-1`, return it. If `store < k-1`, continue in
   `[store+1, hi]`; otherwise in `[lo, store-1]`.

Unlike quicksort, only ONE side is kept each round, so the expected work is
`n + n/2 + n/4 + ... = O(n)`.

## Complexity

| | Time | Space |
|---|---|---|
| average | O(n) | O(n) (the copy) |
| worst (last-element pivot on sorted / all-equal input) | O(n^2) | O(n) |

A random pivot makes O(n) expected on every input; median-of-medians
guarantees O(n) in the worst case.

## When to use it

Medians, percentiles, "top k" when the top k need not be sorted. If you
need many order statistics of the same data, sort once instead. For a
stream, use a heap of size k.

## API

```go
func Quickselect(items []int, k int) (int, error) // ErrKOutOfRange
```

## Usage

```go
v, _ := quickselect.Quickselect([]int{3, 2, 1, 5, 6, 4}, 2) // 2
```

## Common mistakes

* **Treating k as 0-based.**
* **Recursing into both sides** (that is quicksort, O(n log n)).
* **A Hoare-style partition that does not move on equal keys**: an infinite
  loop on all-equal input.
* **Partitioning the caller's slice** instead of a copy.

## Related lessons

* [Quick sort](../../sorting/quicksort/README.md): the same idea, but it
  sorts both sides (that lesson uses a median-of-three pivot and a three-way
  partition).
* [Merge sort / inversions](../mergesort/README.md)
