# Merge sort, framed as inversion counting (Go)

Package `tutorials/dsa/algorithms/divideandconquer/mergesort`, file `inversions.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/divideandconquer/mergesort/demo
```

The plain sort is in [sorting/mergesort](../../sorting/mergesort/README.md);
this lesson uses the same algorithm to show how a divide-and-conquer
*combine* step can compute something extra for free.

## What it is

An **inversion** is a pair of positions `i < j` with `a[i] > a[j]`. Counting
them measures how unsorted a list is (0 = sorted, `n(n-1)/2` = reversed) and
equals the number of swaps bubble/insertion sort would make. Equal values
are not inversions.

## How it works

1. **Divide**: split the slice in half.
2. **Conquer**: recursively sort each half and count its inversions.
3. **Combine**: merge the two sorted halves. When the next value comes from
   the *right* half, it is smaller than every value still waiting in the
   left half, and all of those were before it: add `len(left) - i`.
4. On a tie take the left value (`<=`), so equal pairs are not counted and
   the sort stays stable.
5. Total = left count + right count + cross count.

## Complexity

| | Time | Space |
|---|---|---|
| `MergeSortCountInversions` | O(n log n) | O(n) |

The brute-force double loop is O(n^2).

## When to use it

Similarity of two rankings (Kendall tau distance), "how many swaps to sort",
counting pairs that satisfy an order condition across two halves (the same
trick counts "reverse pairs", "smaller numbers after self").

## API

```go
type Result struct { Sorted []int; Inversions int } // JSON: sorted, inversions
func MergeSortCountInversions(items []int) Result    // items unchanged
```

## Usage

```go
r := mergesort.MergeSortCountInversions([]int{2, 4, 1, 3, 5})
// r.Sorted == [1 2 3 4 5], r.Inversions == 3
```

## Common mistakes

* **`<` instead of `<=` in the merge**: equal pairs get counted
  (`[2, 2, 2, 2]` must be 0).
* **Adding 1** instead of `len(left) - i` when a right value is taken.
* **Using a 32-bit counter**: n = 100,000 reversed already has ~5 * 10^9.

## Related lessons

* [Merge sort (sorting)](../../sorting/mergesort/README.md)
* [Quickselect](../quickselect/README.md), [Closest pair](../closestpair/README.md)
