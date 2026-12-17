# Three sum (Go)

Package `tutorials/dsa/algorithms/twopointers/threesum`, file `three_sum.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/twopointers/threesum/demo
```

## What it is

All distinct value triplets `[a, b, c]` from three different positions with
`a + b + c == target`. Each triplet is sorted, the list is sorted, and no
triplet appears twice even if the input has many duplicates.

## How it works

1. Sort a copy of the input.
2. For each `i` (skip it if `a[i] == a[i-1]`), set `lo = i + 1`,
   `hi = n - 1` and look for `a[lo] + a[hi] == target - a[i]`:
   * sum too small: `lo++`; too large: `hi--`;
   * hit: record it, move `lo` past all copies of `a[lo]`, then `hi--`.
3. The triplets come out sorted because `i`, `lo`, `hi` scan values in order.

The inner loop is the [pair sum](../pairsum/README.md) lesson run once per `i`.

## Complexity

| | Time | Space |
|---|---|---|
| `ThreeSum` | O(n^2) | O(n) (the sorted copy) |

Brute force over all triples is O(n^3).

## When to use it

"Find k numbers adding up to X" (generalises to k-sum in O(n^(k-1))),
closest-sum variants, triangle counting. If you only need *whether* a
triplet exists and the values are small, a hash set can also work.

## API

```go
func ThreeSum(nums []int, target int) [][]int // [] if fewer than 3 numbers
```

## Usage

```go
threesum.ThreeSum([]int{-1, 0, 1, 2, -1, -4}, 0) // [[-1 -1 2] [-1 0 1]]
```

## Common mistakes

* **Duplicate triplets**: forgetting to skip equal `a[i]` or equal `a[lo]`
  after a hit.
* **Hard-coding target 0.**
* **Skipping duplicates before using them once**: `[-1, -1, 2]` needs both -1s.

## Related lessons

* [Pair sum](../pairsum/README.md), [Remove duplicates](../removeduplicates/README.md)
