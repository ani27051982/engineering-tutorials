# Remove duplicates from a sorted slice (Go)

Package `tutorials/dsa/algorithms/twopointers/removeduplicates`, file
`remove_duplicates.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/twopointers/removeduplicates/demo
```

## What it is

Keep one copy of each value of an **ascending** slice. A "slow" pointer
marks the end of the kept values and a "fast" pointer scans ahead. This
version returns a **new** slice and leaves the input untouched.

## How it works

1. `out` starts empty (capacity `len(sorted)`); its end is the slow pointer.
2. For each `x` (the fast pointer): if `out` is empty or `x` differs from
   the last kept value, append `x`.
3. Return `out`.

Because the input is sorted, equal values are adjacent, so comparing with
the last kept value is enough.

## Complexity

O(n) time, O(n) space for the result (the in-place variant is O(1)).

## When to use it

De-duplicating sorted data, merging sorted lists without repeats, the
"compact" step after sorting.

## API

```go
func RemoveDuplicates[T comparable](sorted []T) []T // new slice, never nil
```

Real Go code: `slices.Compact` (in place).

## Usage

```go
removeduplicates.RemoveDuplicates([]int{1, 1, 2, 3, 3}) // [1 2 3]
```

## Common mistakes

* **Running it on unsorted input**: only *adjacent* duplicates are removed.
* **Reading `out[len(out)-1]` when `out` is empty.**
* **Modifying the caller's slice** behind an API that promises a new one.
