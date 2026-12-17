# Bubble sort (Go)

Package `tutorials/dsa/algorithms/sorting/bubblesort`, file `bubble_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/bubblesort/demo
```

## What it is

The simplest exchange sort: walk the slice, swap every pair of neighbours
that is out of order, repeat. Large elements "bubble" to the end one pass at
a time. Like every sort in this repo, `BubbleSort` returns a **new** slice
and never modifies its input.

## How it works

1. Copy the input.
2. Pass over `out[0..end]`: for each `i < end`, if `out[i+1] < out[i]`
   (strictly), swap them.
3. After the pass the largest element of `out[0..end]` sits at `end`, so the
   next pass can stop one element earlier (`end--`).
4. If a whole pass made **no swap**, every neighbour pair is in order, so the
   slice is sorted: stop early.

## Complexity

| Case | Time | Why |
|---|---|---|
| Best (sorted input) | O(n) | one pass, no swap, early exit |
| Average / worst (reversed) | O(n^2) | about n^2/2 comparisons and swaps |
| Extra space | O(1) | besides the output copy |

Stable: yes (only strictly smaller elements move left).

## When to use it

* Teaching: it is the easiest sort to reason about and to prove correct.
* Detecting "already sorted" in one O(n) pass.
* Almost never in real code: insertion sort does the same job with fewer
  writes, and `slices.Sort` is far faster on anything big.

## API

```go
func BubbleSort[T cmp.Ordered](xs []T) []T                       // new slice, never nil
func BubbleSortFunc[T any](xs []T, compare func(a, b T) int) []T // stable, by comparator
```

`compare` follows the `slices.SortFunc` convention (negative, zero, positive);
`cmp.Compare` is a ready-made one for ordered types.

## Usage

```go
bubblesort.BubbleSort([]int{5, 1, 4, 2, 8}) // [1 2 4 5 8]

type person struct{ name string; age int }
byAge := func(a, b person) int { return cmp.Compare(a.age, b.age) }
bubblesort.BubbleSortFunc(people, byAge) // equal ages keep their order
```

## Common mistakes

* **No early exit**: still correct, but sorted input costs O(n^2) instead of
  O(n). The unit test `TestSortedInputNeedsOnePass` guards it.
* **Swapping on `<=`**: equal elements swap places and the sort is no longer
  stable (and does pointless work).
* **Not shrinking the inner loop**: correct but compares against the already
  placed maximums on every pass.
* **`a - b` as a comparator** for large ints: it can overflow; use
  `cmp.Compare`.

## Related lessons

[Insertion sort](../insertionsort/README.md) (also O(n) on sorted input, fewer
writes), [selection sort](../selectionsort/README.md), [Shell sort](../shellsort/README.md).
