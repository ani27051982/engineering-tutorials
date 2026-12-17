# N-queens (Go)

Package `tutorials/dsa/algorithms/backtracking/nqueens`, file `nqueens.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/backtracking/nqueens/demo
```

## What it is

Place `n` queens on an `n x n` board so that no two share a row, column or
diagonal. A solution is written as the queen's column in each row:
`[1, 3, 0, 2]` for one of the two 4-queens solutions.

## How it works

1. Put exactly one queen per row, starting at row 0.
2. In each row try columns `0..n-1`; skip a column if its column, its `\`
   diagonal (`row - col`) or its `/` diagonal (`row + col`) is already used.
3. Mark the three, recurse to the next row, then **unmark** them and try the
   next column (backtrack).
4. Reaching row `n` means all queens are placed: record a copy.

Trying columns in ascending order produces the solutions in lexicographic
order. `n = 0` has one solution, the empty board.

## Complexity

| | Time | Space |
|---|---|---|
| `NQueensSolutions`, `NQueensCount` | O(n!) worst case | O(n) + output |

The boolean arrays make each safety check O(1).

## When to use it

The textbook constraint-satisfaction problem; the same pattern solves
scheduling with conflicts, graph colouring and puzzles. For a *single*
solution on large boards, a constructive formula or min-conflicts local
search is much faster.

## API

```go
func NQueensSolutions(n int) ([][]int, error) // ErrNegativeN
func NQueensCount(n int) (int, error)
```

## Usage

```go
sols, _ := nqueens.NQueensSolutions(4) // [[1 3 0 2] [2 0 3 1]]
c, _ := nqueens.NQueensCount(8)        // 92
```

## Common mistakes

* **Checking only one diagonal direction.**
* **Appending the live `cols` slice** to the output instead of a copy.
* **Reporting a partial board** for n = 2 or 3, which have no solution.

## Related lessons

* [Sudoku solver](../sudokusolver/README.md), [Permutations](../permutations/README.md):
  a solution is a permutation of columns with extra constraints.
