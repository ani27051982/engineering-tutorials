# Exponential search (Go)

Package `tutorials/dsa/algorithms/searching/exponentialsearch`, file
`exponential_search.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/exponentialsearch/demo
```

## What it is

Also called doubling or galloping search. It first finds a range that must
contain the target by doubling an index (1, 2, 4, 8, ...), then runs binary
search inside that range. Its cost depends on **where** the target is, not
on the length of the slice. Returns the **leftmost** index or `-1`.

## How it works

1. Empty slice: `-1`.
2. `bound = 1`; while `bound < n` and `xs[bound] < target`: `bound *= 2`.
3. Everything before `bound/2` is smaller than the target. Run a lower-bound
   binary search over `[bound/2, min(bound, n-1) + 1)`.
4. If that position is in range and holds the target, return it; otherwise
   `-1`.

## Complexity

| | Cost |
|---|---|
| Time | O(log i), `i` = position of the answer (at most O(log n)) |
| Extra space | O(1) |

## When to use it

* Unbounded or very long sorted sequences (a stream, a huge file, a sorted
  API you can only index) where the target is probably near the front.
* Merging sorted lists of very different lengths: Timsort's galloping mode is
  exponential search.
* For an ordinary slice with no locality, plain binary search is just as good.

## API

```go
func ExponentialSearch[T cmp.Ordered](xs []T, target T) int // leftmost index or -1
```

## Usage

```go
exponentialsearch.ExponentialSearch([]int{100, 105, 110, 115, 120}, 115) // 3
```

## Common mistakes

* **Starting `bound` at 0**: `0 * 2` stays 0 forever.
* **Searching `[bound/2, bound)`** instead of up to and including
  `min(bound, n-1)`: misses the target when it sits exactly at `bound` (for
  example the last element of a 17-element slice).
* **Starting the binary search at `bound/2 + 1`**: misses index 0 or a
  leftmost duplicate at `bound/2`.

## Related lessons

[Binary search](../binarysearch/README.md) (the second phase),
[jump search](../jumpsearch/README.md), [Timsort](../../sorting/timsort/README.md) (galloping).
