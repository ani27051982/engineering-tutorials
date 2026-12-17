# Pair sum in a sorted slice (Go)

Package `tutorials/dsa/algorithms/twopointers/pairsum`, file `pair_sum.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/twopointers/pairsum/demo
```

## What it is

Find two positions `i < j` in an **ascending** slice whose values add up to
a target. Two pointers start at the two ends and move towards each other,
turning the O(n^2) "try every pair" into one O(n) pass.

## How it works

1. `i = 0`, `j = len - 1`.
2. While `i < j`: `sum = sorted[i] + sorted[j]`.
   * `sum == target`: return `[i, j]`.
   * `sum < target`: `sorted[i]` is too small to pair with anything at or
     left of `j`, so `i++`.
   * `sum > target`: `sorted[j]` is too large for anything at or right of
     `i`, so `j--`.
3. Return `[]` (empty, never nil).

With duplicates there can be several valid pairs; this exact loop decides
which one is returned, and the shared fixtures expect that one.

## Complexity

O(n) time, O(1) space.

## When to use it

Two-sum on sorted data (or after sorting, O(n log n)), the inner step of
three-sum, closest-pair-to-target. On unsorted data a hash set gives O(n)
without sorting.

## API

```go
func PairSum(sorted []int, target int) []int // [i, j] or []
```

## Usage

```go
pairsum.PairSum([]int{3, 8, 12, 15, 21}, 27) // [2 3] (12 + 15)
```

## Common mistakes

* **`i <= j`**: an element would be paired with itself.
* **Running it on unsorted input**: the "move the smaller side" argument no
  longer holds.
* **Returning nil** for "not found": JSON then encodes `null`, not `[]`.
