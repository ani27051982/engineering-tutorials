# N-queens (R)

File: [`n_queens.R`](n_queens.R) · functions `n_queens_solutions(n)`, `n_queens_count(n)`

## What it is
Place `n` queens on an `n × n` board so that no two share a row, column or
diagonal. A solution is written as the queen's **column for each row**
(0-based, row 0 first): `c(1, 3, 0, 2)` is one of the two 4-queens solutions.

## How it works
1. One queen per row, so fill rows top to bottom.
2. In row `r` try columns `0..n-1`; a column is safe when its column, its
   `/` diagonal (`r + c` constant) and its `\` diagonal (`r - c` constant)
   are all free. Three logical vectors make that test O(1).
3. Place the queen, recurse into row `r + 1`, then **undo** the placement
   (backtrack) and try the next column.
4. Reaching row `n` records a solution. Because columns are tried in
   increasing order, solutions come out in lexicographic order.

## Complexity
| | Time | Space |
|---|---|---|
| `n_queens_solutions`, `n_queens_count` | O(n!) worst case (far less with pruning) | O(n) + output |

## When to use it
The standard introduction to backtracking and constraint pruning; the same
shape solves timetabling, graph colouring and other constraint problems.

## When not to
To find *one* solution for large n, use a constructive formula or a local
search (min-conflicts); enumerating all solutions grows exponentially
(n = 8 has 92, n = 14 already has 365,596).

## API
* `n_queens_solutions(n)`: list of numeric vectors in lexicographic order;
  `n = 0` gives `list(numeric(0))` (one empty board); n = 2, 3 give `list()`.
* `n_queens_count(n)`: the number of solutions (92 for n = 8).

`tutorial_value_error` for negative or non-whole `n`.

## Usage
```r
source("load_all.R")
n_queens_solutions(4)   # list(c(1, 3, 0, 2), c(2, 0, 3, 1))
n_queens_count(8)       # 92
```

## Common mistakes
* Checking only one diagonal direction.
* Returning a partial board when no solution exists (n = 2, 3).
* Forgetting to clear the column/diagonal flags when backtracking.

## How to run
[`n_queens.R`](n_queens.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/backtracking/nqueens/n_queens.R
```

## Related lessons
* [sudokusolver](../sudokusolver/README.md): the same place / recurse / undo loop.
* [permutations](../permutations/README.md): n-queens is a search over column permutations.
