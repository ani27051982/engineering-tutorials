# Heap sort (Go)

Package `tutorials/dsa/algorithms/sorting/heapsort`, file `heap_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/heapsort/demo
```

## What it is

Turn the slice into a binary **max-heap** (every parent >= its children,
stored implicitly: the children of index `i` are `2i+1` and `2i+2`), then
repeatedly move the maximum to the end. Returns a **new** slice.

## How it works

1. Copy the input.
2. Heapify bottom-up: for `i = n/2-1` down to `0`, sift `out[i]` down.
   Leaves (indices >= n/2) are already heaps.
3. For `end = n-1` down to `1`: swap the root (the maximum) with `out[end]`,
   then sift the new root down within `out[:end]`.
4. Sift down = swap with the larger child until neither child is larger.

## Complexity

| Case | Time | Extra space |
|---|---|---|
| Best, average, worst | O(n log n) | O(1) besides the output copy |

Building the heap bottom-up is O(n); each of the n extractions is O(log n).
Stable: no.

## When to use it

* You need O(n log n) worst case **and** O(1) extra memory.
* Introsort (C++ `std::sort`) falls back to heap sort when quick sort
  recurses too deep.
* For "top k" problems, a heap of size k is better than sorting everything
  (see `datastructures/heap`).

## API

```go
func HeapSort[T cmp.Ordered](xs []T) []T // new slice, never nil
```

## Usage

```go
heapsort.HeapSort([]int{42, 7, 19, 7, -3}) // [-3 7 7 19 42]
```

## Common mistakes

* **Heapifying top-down with sift-down**: the loop must start at the last
  parent and go towards the root.
* **Sifting within the whole slice** after a swap instead of within
  `out[:end]`: the sorted tail gets pulled back into the heap.
* **Off-by-one child indices** (`2i` and `2i+1` are for 1-based heaps).
