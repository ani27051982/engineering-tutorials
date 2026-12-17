# Counting sort (Go)

Package `tutorials/dsa/algorithms/sorting/countingsort`, files `counting_sort.go` and `counting_sort_by_key.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/countingsort/demo
```

## What it is

A non-comparison sort for integers: count how many times each value occurs,
then write each value out that many times. It never compares two elements,
which is how it beats the O(n log n) lower bound for comparison sorts.
Returns a **new** slice.

## How it works

1. Find `min` and `max` of the input; `k = max - min + 1`.
2. Make `counts` of length `k`; for each `x`, increment `counts[x - min]`
   (the offset makes negative numbers work).
3. Walk `counts` in order and append `offset + min` `counts[offset]` times.

## Complexity

| Case | Time | Space |
|---|---|---|
| All | O(n + k) | O(n + k) |

`k` is the value range, not the number of elements. Stable: this
value-only version has nothing to keep stable; the record-sorting variant
(prefix sums, then place from the right) is stable and is what radix sort
builds on.

## When to use it

* Integers (or keys mapped to integers) from a **small range**: ages, grades,
  bytes, digits.
* As the per-digit step of radix sort.
* Not for a few values spread over a huge range: `[0, 1_000_000_000]`
  allocates a billion counters.

## API

```go
func CountingSort(xs []int) []int                          // new slice, never nil
func CountingSortByKey[T any](xs []T, key func(T) int) []T // stable, by an int key
```

`CountingSortByKey` (file `counting_sort_by_key.go`) moves whole elements:
counts, then prefix sums (one past the last slot of each key), then it walks
the input from **right to left**, decrementing the slot counter and placing
each element. Walking right to left is what keeps equal keys in input order;
walking left to right with those end positions would reverse them.

## Usage

```go
countingsort.CountingSort([]int{3, -1, 2, 3, 0}) // [-1 0 2 3 3]
```

## Common mistakes

* **Indexing `counts[x]` without subtracting `min`**: negative values
  panic, and a range like `[1000, 1010]` wastes 1000 counters.
* **Using it when `k` is much larger than `n`**: time and memory grow with
  `k`.
