# Timsort (Go)

Package `tutorials/dsa/algorithms/sorting/timsort`, file `tim_sort.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/sorting/timsort/demo
```

## What it is

The hybrid merge sort Tim Peters wrote for Python in 2002, now also used by
Java (for objects), Android, V8 and Swift. Real data is often partly sorted;
Timsort finds the sorted stretches ("runs") that are already there and
merges them, so sorted or nearly sorted input costs about O(n). This lesson
is a simplified version: `MinRun` fixed at 32 and no galloping mode. Like
every sort in this repo, it returns a **new** slice and never modifies its
input.

## How it works

1. **Find a natural run** from the current position: either non-descending
   (`a[i] <= a[i+1]`) or **strictly** descending (`a[i] > a[i+1]`), which is
   reversed in place. A run with equal neighbours is never reversed, because
   that would swap equal keys.
2. **Extend short runs.** If the run is shorter than
   `min(MinRun, remaining)`, grow it to that length with binary insertion
   sort, inserting each element after any equal keys (upper bound).
3. **Push and merge.** Push `(start, length)` on a run stack. With lengths
   `..., W, Z, Y, X` (X on top), while `Z <= Y + X` or `W <= Z + Y`, merge Y
   with the smaller of Z and X; else while `Y <= X`, merge Y and X. This
   keeps the lengths growing like Fibonacci numbers down the stack, so the
   stack stays O(log n) high and merges stay balanced.
4. **Collapse** what is left when the input is used up.

Every merge takes from the left run on ties. Steps 1, 2 and 4 together make
Timsort stable.

## Complexity

| Case | Time |
|---|---|
| Already sorted or reversed | O(n) (one run, no merge) |
| Worst | O(n log n) |
| Extra space | O(n) (the merge buffer) |

Stable: yes.

## When to use it

* It is the default sort of Python, Java (objects) and others because it is
  stable and adapts to real-world partial order.
* In Go, `slices.SortStableFunc` gives you a stable sort; `slices.Sort` is
  pdqsort (not stable, but faster on random data).
* Implementing it yourself is mainly a lesson in run detection and merge
  policies.

## API

```go
const MinRun = 32
func TimSort[T cmp.Ordered](xs []T) []T                        // new slice, never nil
func TimSortFunc[T any](xs []T, compare func(a, b T) int) []T  // stable, by comparator
```

## Usage

```go
timsort.TimSort([]int{1, 4, 6, 9, 2, 3, 5, 8}) // [1 2 3 4 5 6 8 9]

bySeverity := func(a, b line) int { return cmp.Compare(a.severity, b.severity) }
timsort.TimSortFunc(logs, bySeverity) // equal severities stay in time order
```

## Common mistakes

* **Reversing a non-strictly descending run** (`5a 5b 4` treated as
  descending): equal keys swap and stability is lost.
* **Lower-bound binary insertion**: inserting before equal keys breaks
  stability.
* **The original 2-condition invariant** (`Z > Y + X`, `Y > X` only on the top
  three): it can leave the stack in a bad state; the `W` check fixes it.
* **Merges that take from the right on ties.**

## Related lessons

[Merge sort](../mergesort/README.md) (the merge), [insertion sort](../insertionsort/README.md)
(the run extension), [Shell sort](../shellsort/README.md).
