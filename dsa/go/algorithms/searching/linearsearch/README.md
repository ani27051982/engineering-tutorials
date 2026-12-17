# Linear search (Go)

Package `tutorials/dsa/algorithms/searching/linearsearch`, file `linear_search.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/linearsearch/demo
```

## What it is

Check every element from the front until one equals the target. The simplest
search, and the only one that works on unsorted data without preparation.

## How it works

1. For `i = 0, 1, ..., n-1`: if `xs[i] == target`, return `i`.
2. If the loop ends, return `-1`.

## Complexity

| Case | Time | Space |
|---|---|---|
| Best (first element) | O(1) | O(1) |
| Average / worst | O(n) | O(1) |

## When to use it

* Unsorted data, a single lookup, or very small slices (often faster than
  binary search below ~16 elements thanks to the CPU cache).
* Any `comparable` type, even ones with no ordering.
* Many lookups on the same large data: sort once and use binary search, or
  build a hash table.

## API

```go
func LinearSearch[T comparable](xs []T, target T) int // first index or -1
```

Real Go code: `slices.Index`.

## Usage

```go
linearsearch.LinearSearch([]string{"kim", "ana", "lee", "ana"}, "ana") // 1
```

## Common mistakes

* **Returning the last match** by not stopping at the first one.
* **Sorting first just to binary search once**: O(n log n) to save O(n).
