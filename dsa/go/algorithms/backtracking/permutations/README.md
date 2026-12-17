# Permutations (Go)

Package `tutorials/dsa/algorithms/backtracking/permutations`, file `permutations.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/backtracking/permutations/demo
```

## What it is

All `n!` orderings of a list. `[1, 2, 3]` has 6.

## How it works

1. Keep the permutation being built (`cur`) and a `used[]` flag per position.
2. If `cur` is full, record a **copy** of it.
3. Otherwise, for each unused position `i` in increasing order: mark it,
   append `items[i]`, recurse, then pop and unmark (backtrack).

Choosing positions in increasing order yields the permutations in
lexicographic order of their *index* sequences. Values are never compared,
so duplicates are not merged (`[1, 1, 2]` gives 6 lists) and the input is
never sorted.

## Complexity

| | Time | Space |
|---|---|---|
| `Permutations` | O(n * n!) | O(n) + output |

## When to use it

Brute force over orderings for small n (travelling salesman for n <= 10,
seating plans, testing all argument orders). For "next permutation" one at a
time, use the in-place next-permutation step instead of generating all.

## API

```go
func Permutations(items []int) [][]int // [] -> [[]]
```

## Usage

```go
permutations.Permutations([]int{1, 2, 3})
// [[1 2 3] [1 3 2] [2 1 3] [2 3 1] [3 1 2] [3 2 1]]
```

## Common mistakes

* **Swap-based generation** (swap `i` with each later position): valid, but a
  different order.
* **Sorting the input first**: changes the order for unsorted input.
* **Appending the live `cur` slice**: every stored permutation then aliases
  the same backing array.

## Related lessons

* [Subsets](../subsets/README.md), [N-queens](../nqueens/README.md)
