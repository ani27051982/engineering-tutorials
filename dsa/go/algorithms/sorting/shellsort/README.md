# Shell sort (Go)

Package `tutorials/dsa/algorithms/sorting/shellsort`, file `shell_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/shellsort/demo
```

## What it is

Insertion sort is fast on almost sorted data but moves each element only one
step at a time. Shell sort (Donald Shell, 1959) first insertion-sorts
elements that are far apart, so out-of-place elements travel long distances
cheaply, then shrinks the gap until it is 1. Like every sort in this repo,
`ShellSort` returns a **new** slice and never modifies its input.

## How it works

1. Copy the input. Start with `gap = n/2`.
2. For every `i` from `gap` to `n-1`: take `x = out[i]` and shift elements
   `gap` positions right while they are greater than `x`, exactly like
   insertion sort but in steps of `gap`. Drop `x` into the hole.
3. Now the slice is *gap-sorted* (every chain `k, k+gap, k+2gap, ...` is
   sorted). Halve the gap and repeat.
4. The last round uses `gap = 1`: a normal insertion sort, which is cheap
   because the earlier rounds left very little disorder.

Gap sequence used: Shell's original `n/2, n/4, ..., 1`.

## Complexity

| Case | Time | Notes |
|---|---|---|
| Worst (these gaps) | O(n^2) | Knuth's or Ciura's gaps do better (O(n^1.5) and below) |
| Typical random data | roughly O(n^1.25 .. n^1.5) | no tight analysis is known |
| Extra space | O(1) | besides the output copy, no recursion |

Stable: **no**.

## When to use it

* Small to medium arrays where you want something better than O(n^2)
  insertion sort without recursion or extra memory (embedded code, the
  `qsort` of some small C libraries).
* Not when you need stability or a guaranteed O(n log n).

## API

```go
func ShellSort[T cmp.Ordered](xs []T) []T // new slice, never nil
```

## Usage

```go
shellsort.ShellSort([]int{8, 7, 6, 5, 4, 3, 2, 1}) // [1 2 3 4 5 6 7 8]
```

## Common mistakes

* **Ending without a gap of 1**: the slice is only gap-sorted, not sorted.
* **Comparing with `out[j-1]`** instead of `out[j-gap]` inside the gapped
  insertion.
* **Expecting stability**: gapped moves jump over equal elements.

## Related lessons

[Insertion sort](../insertionsort/README.md) (the gap-1 round), [Timsort](../timsort/README.md),
[quick sort](../quicksort/README.md).
