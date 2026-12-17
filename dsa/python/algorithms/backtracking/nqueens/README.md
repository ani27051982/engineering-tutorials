# N-queens

## What it is
Place `n` queens on an `n × n` chess board so that no two share a row, a column or a
diagonal. A solution is written as the queen's column in each row, row 0 first:
for `n = 4` the two solutions are `[1, 3, 0, 2]` and `[2, 0, 3, 1]`.

```python
n_queens_solutions(n: int) -> list[list[int]]  # all solutions, lexicographic order
n_queens_count(n: int) -> int
```

`n = 0` has one solution, the empty board (`[[]]`, count 1); `n = 2, 3` have none.
Raises `ValueError` for `n < 0`.

## How it works
1. Put exactly one queen per row, so rows never clash.
2. In row `r`, try columns `0..n-1`. A column is safe if no earlier queen uses
   * the same column (`col_used[c]`),
   * the same "/" diagonal, where `r + c` is constant (`diag_used[r + c]`),
   * the same "\\" diagonal, where `r - c` is constant (`anti_used[r - c + n - 1]`).
3. If safe: mark the three arrays, place the queen, recurse into row `r + 1`, then
   **undo** the marks (backtrack) and try the next column.
4. Reaching row `n` means all queens are placed: record a copy.

Trying columns in increasing order makes the solutions come out lexicographically sorted.

Counts for n = 0..8: 1, 1, 0, 0, 2, 10, 4, 40, 92.

## Complexity
O(n!) time in the worst case (row `r` has at most `n - r` free columns), far less in
practice because of diagonal pruning. O(n) extra space; the output itself is
`count × n`. The three boolean arrays make each safety check O(1) instead of O(n).

## When to use it
* The standard first backtracking problem: choose, check constraints, recurse, undo.
* The same skeleton solves sudoku, graph colouring, exact cover and crossword filling.
* For one solution of a huge board, constructive formulas or local search
  (min-conflicts) are far faster than enumeration.

## Usage
```python
from algorithms.backtracking.nqueens import n_queens_count, n_queens_solutions

assert n_queens_solutions(4) == [[1, 3, 0, 2], [2, 0, 3, 1]]
assert n_queens_count(8) == 92
```

## Common mistakes
* Checking only one diagonal direction: accepts boards where queens attack along the other.
* Forgetting to undo the marks: later branches see phantom queens and miss solutions.
* Appending the live `columns` list instead of a copy: every stored solution ends up empty.
* Returning a partial board for `n = 2` or `3` instead of no solution.

## How to run
Run the demo in `main()` at the end of `n_queens.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.backtracking.nqueens.n_queens
```

## Related lessons
[Sudoku solver](../sudokusolver/README.md), [permutations](../permutations/README.md)
(n-queens is a permutation of columns with extra constraints).
