# Radix sort (Go)

Package `tutorials/dsa/algorithms/sorting/radixsort`, file `radix_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/radixsort/demo
```

## What it is

A non-comparison sort for integers: instead of comparing keys, distribute
them by one decimal digit at a time, starting from the ones digit (LSD =
least significant digit first). Like every sort in this repo, it returns a
**new** slice and never modifies its input.

## How it works

1. Copy the input. Find `min` and `max` of the keys; `span = max - min`.
2. Shift: digits are taken from `key - min`, which is never negative. Whole
   elements are moved, so nothing has to be shifted back.
3. For `place = 1, 10, 100, ...`:
   * walk the slice in order and append each element to bucket
     `(key - min) / place % 10`;
   * read the ten buckets back in order 0..9.
4. Stop after the pass where `place * 10 > span` (at least one pass).

Why it works: each pass is **stable**, so after the pass for digit `d` the
slice is sorted by the last `d + 1` digits; equal digits keep the order the
earlier passes produced. After the most significant digit it is fully sorted.

## Complexity

| | Cost |
|---|---|
| Time | O(d * (n + 10)), `d` = number of digits of `max - min` |
| Extra space | O(n) for the buckets |

Stable: yes.

## When to use it

* Many integers (or fixed-length strings, dates, IP addresses) with a modest
  number of digits: it beats O(n log n) sorts when `d` is small compared with
  `log n`.
* Not for floating point or arbitrary comparison orders, and not when the
  range has many digits but `n` is small.

## API

```go
func RadixSort(xs []int) []int                                // new slice, never nil
func RadixSortByKey[T any](xs []T, key func(T) int) []T       // stable, by an int key
```

## Usage

```go
radixsort.RadixSort([]int{170, 45, 75, -90, 802, 24, 2, -66})
// [-90 -66 2 24 45 75 170 802]

radixsort.RadixSortByKey(orders, func(o order) int { return o.postcode })
```

## Common mistakes

* **Negative numbers**: `-45 % 10` is `-5` in Go (and in C, Java, Rust), an
  invalid bucket. Shift by the minimum first. (Python's `%` would give 5 and
  silently mis-order negatives instead.)
* **An unstable pass** (for example writing buckets back in reverse): later
  passes destroy the order of earlier ones and the result is wrong, not just
  unstable.
* **Stopping on `place > max`** instead of `place > max - min`: with a shift,
  the span decides how many digits there are.
* **Overflow of `max - min`**: it reaches 2*10^9 for values in
  [-10^9, 10^9], too much for 32 bits, and up to 2^64 - 1 for two `int`s of
  opposite sign, too much for `int`. This lesson shifts in `uint64`.

## Related lessons

[Counting sort](../countingsort/README.md) (one pass over the whole key range),
[bucket sort](../bucketsort/README.md).
