# Selection sort (Go)

Package `tutorials/dsa/algorithms/sorting/selectionsort`, file `selection_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/selectionsort/demo
```

## What it is

Find the smallest element, put it first; find the smallest of the rest, put
it second; and so on. Like every sort in this repo, `SelectionSort` returns a
**new** slice and never modifies its input.

## How it works

1. Copy the input.
2. For `i = 0, 1, ...`: scan `out[i:]` for the index of its minimum (the
   first one on ties, using a strict `<`).
3. Swap that minimum into position `i`. Now `out[:i+1]` holds the `i+1`
   smallest elements in order.
4. Stop when `i` reaches the end.

## Complexity

| Case | Time | Why |
|---|---|---|
| Every case | O(n^2) | the scan of the suffix always runs to the end |
| Swaps | at most n-1 | one per position |
| Extra space | O(1) | besides the output copy |

Stable: **no**. Example: `[2a, 2b, 1]` becomes `[1, 2b, 2a]` because the
first swap jumps `2a` over `2b`.

## When to use it

* When writes are far more expensive than reads (flash memory, moving heavy
  physical items): it does the fewest swaps of the simple sorts.
* Tiny inputs in teaching code.
* Not when the input may already be sorted: unlike insertion and bubble sort
  it never finishes early.

## API

```go
func SelectionSort[T cmp.Ordered](xs []T) []T // new slice, never nil
```

## Usage

```go
selectionsort.SelectionSort([]int{11, 3, 7, 3, 1}) // [1 3 3 7 11]
```

## Common mistakes

* **Expecting stability**: use insertion sort or merge sort when equal keys
  must keep their order.
* **Swapping inside the inner loop** every time a smaller element is seen:
  still sorts, but turns the "few swaps" advantage into O(n^2) swaps.
* **Starting the inner loop at `i`** instead of `i+1`: harmless but wasteful.

## Related lessons

[Bubble sort](../bubblesort/README.md), [insertion sort](../insertionsort/README.md),
[heap sort](../heapsort/README.md) (selection sort with a heap to find the
extreme element in O(log n)).
