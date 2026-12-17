# Bucket sort (Go)

Package `tutorials/dsa/algorithms/sorting/bucketsort`, file `bucket_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/bucketsort/demo
```

## What it is

Split the key range `[min, max]` into `n` equal-width buckets, drop every
element into its bucket, sort each (small) bucket and concatenate. When the
keys are spread evenly, each bucket holds about one element and the whole
sort is linear. Like every sort in this repo, it returns a **new** slice and
never modifies its input.

## How it works

1. `n = len(xs)`; find `min` and `max`; `width = max - min + 1`.
2. Element with key `k` goes to bucket `(k - min) * n / width` (integer
   division). That index is always in `[0, n-1]`; the `+ 1` in `width` is
   what keeps the maximum out of bucket `n`.
3. Elements are distributed in input order.
4. Insertion-sort each bucket (stable, and fast for tiny buckets).
5. Concatenate the buckets in order: bucket `i` only holds keys smaller than
   those of bucket `i + 1`, so the result is sorted.

## Complexity

| Case | Time |
|---|---|
| Keys spread uniformly | O(n) expected |
| Worst (all keys in one bucket) | O(n^2) (insertion sort of everything) |
| Extra space | O(n) |

Stable: yes, as a consequence of steps 3 and 4.

## When to use it

* Data known to be roughly uniform over a range: sensor readings, hash
  values, random numbers, percentages.
* Not for clustered or skewed data: a few huge buckets make it quadratic.
  Use merge sort or radix sort instead.

## API

```go
func BucketSort(xs []int) []int                          // new slice, never nil
func BucketSortByKey[T any](xs []T, key func(T) int) []T // stable, by an int key
```

## Usage

```go
bucketsort.BucketSort([]int{78, 17, 39, 26, 72, 94, 21, 12, 23, 68})
// [12 17 21 23 26 39 68 72 78 94]
```

## Common mistakes

* **Dividing by `max - min`**: the maximum maps to bucket `n` (index out of
  range), and `max == min` divides by zero.
* **Overflow** in `(k - min) * n` with 32-bit integers: the span can be
  2*10^9.
* **Using an unstable sort inside the buckets** when stability matters.

## Related lessons

[Counting sort](../countingsort/README.md) (one bucket per value),
[radix sort](../radixsort/README.md), [insertion sort](../insertionsort/README.md).
