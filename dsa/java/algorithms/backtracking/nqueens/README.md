# N-queens (`NQueens`)

Place `n` queens on an `n x n` chessboard so that no two attack each other (same row, column
or diagonal). `nQueensSolutions` lists every solution as the queen's column in each row;
`nQueensCount` only counts them.

## How it works
1. There must be exactly one queen per row, so place them row by row.
2. In row `r`, try columns `0..n-1`. Column `c` is safe when no earlier queen uses
   - the same column (`usedColumn[c]`),
   - the same "\\" diagonal, where `r - c` is constant (`usedDiagonal[r - c + n - 1]`),
   - the same "/" diagonal, where `r + c` is constant (`usedAntiDiagonal[r + c]`).
3. If safe, mark the three arrays, recurse into row `r + 1`, then unmark (backtrack).
4. Reaching row `n` means a full solution: record a copy of the columns.

Columns are tried in increasing order, so solutions come out in lexicographic order. `n = 0`
has exactly one solution (the empty board `[]`); `n = 2` and `n = 3` have none.

| n | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 |
|---|---|---|---|---|---|---|---|---|---|
| solutions | 1 | 1 | 0 | 0 | 2 | 10 | 4 | 40 | 92 |

## Complexity
| Time | Space |
|---|---|
| O(n!) worst case (much less with pruning) | O(n) besides the output |

## When to use it
- The classic introduction to backtracking: build a partial answer, prune as soon as it
  breaks a rule, undo and try the next choice. The same skeleton solves sudoku, graph
  colouring, crosswords and other constraint problems.
- For one solution of a huge board, constructive formulas or min-conflicts local search are
  far faster than enumerating.

## Usage
```java
import algorithms.backtracking.nqueens.NQueens;

NQueens.nQueensSolutions(4); // [[1, 3, 0, 2], [2, 0, 3, 1]]
NQueens.nQueensCount(8);     // 92
NQueens.nQueensSolutions(0); // [[]]
```
A negative `n` throws `IllegalArgumentException`.

## Common mistakes
- Checking only one diagonal direction.
- Recording a partial board when a row has no safe column (n = 2 or 3 must give no solutions).
- Forgetting to unmark on the way back, so later branches see phantom queens.
- Adding the live `columns` array instead of a copy.

## How to run
`NQueens` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.backtracking.nqueens.NQueens
# or, without make:
mvn -q compile && java -cp target/classes algorithms.backtracking.nqueens.NQueens
```

## Related lessons
- [sudokusolver](../sudokusolver/README.md), [permutations](../permutations/README.md): the same
  choose / recurse / undo pattern (a solution is a permutation of columns with extra rules).
