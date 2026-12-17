# Jump search (Go)

Package `tutorials/dsa/algorithms/searching/jumpsearch`, file `jump_search.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/searching/jumpsearch/demo
```

## What it is

A search on a **sorted** slice that jumps ahead in fixed-size blocks until it
overshoots, then scans back over one block. It returns the **leftmost** index
of the target, or `-1`.

## How it works

1. `n = len(xs)`; empty slice: `-1`. `step = floor(sqrt(n))`, computed with
   integers (at least 1).
2. `prev = 0, end = step`. While `end < n` and the last element of the
   block, `xs[end-1]`, is `< target`: `prev = end, end += step`.
3. Scan `xs[prev : min(end, n)]` left to right. Return the first index equal
   to target; return `-1` at the first element greater than target or at the
   end of the block.

Every block skipped in step 2 ends below target, so all copies of the target
are in the block scanned in step 3, and scanning from its start finds the
leftmost one.

## Complexity

| | Cost |
|---|---|
| Time | O(sqrt n): at most n/step jumps plus step scanned elements |
| Extra space | O(1) |

## When to use it

* When stepping **backwards** is expensive (tapes, singly linked or
  forward-only storage): jump search only ever moves back once, by at most
  one block.
* On random-access memory binary search (O(log n)) is strictly better.

## API

```go
func JumpSearch[T cmp.Ordered](xs []T, target T) int // leftmost index or -1
```

## Usage

```go
pages := []int{2, 3, 3, 8, 13, 21, 34, 55, 89}
jumpsearch.JumpSearch(pages, 3)  // 1
jumpsearch.JumpSearch(pages, 50) // -1
```

## Common mistakes

* **Jumping while `xs[end] < target`** (the first element of the NEXT block)
  and then returning the first match found: with duplicates straddling a
  block boundary the copy found is not the leftmost.
* **`step = 0`** for small n when computing the root with floats and
  truncating badly; the integer square root of n >= 1 is at least 1.
* **Unsorted input**: like every search here except linear search, the
  result is meaningless.

## Related lessons

[Binary search](../binarysearch/README.md), [exponential search](../exponentialsearch/README.md),
[linear search](../linearsearch/README.md).
