# Backtracking (Go)

Build a solution one choice at a time, and undo the last choice as soon as
it cannot lead to a valid solution: a depth-first search over the tree of
partial solutions. Every lesson here follows the same loop: **choose**
(mark), **explore** (recurse), **un-choose** (unmark). Each algorithm is its
own package with code, unit tests, a runnable `example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| N-queens | [`nqueens/`](nqueens/README.md) | all placements of n non-attacking queens, lexicographic; count | O(n!) | O(n) |
| Sudoku solver | [`sudokusolver/`](sudokusolver/README.md) | 9x9 sudoku, row-major cells, digits 1..9 ascending | O(9^empty) | O(81) |
| Permutations | [`permutations/`](permutations/README.md) | all n! orderings, unused positions in index order | O(n * n!) | O(n) |
| Subsets | [`subsets/`](subsets/README.md) | all 2^n subsets in backtracking pre-order | O(n * 2^n) | O(n) |
| Rat in a maze | [`ratinamaze/`](ratinamaze/README.md) | every simple path through a 0/1 grid, moves D L R U, sorted | O(4^(rows*cols)) | O(rows*cols) |

Space excludes the output, which is often exponential itself.
