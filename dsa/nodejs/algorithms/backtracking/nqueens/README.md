# N-Queens

Place `n` queens on an `n x n` chessboard so that no two attack each other (same row, column
or diagonal). Find every solution.

File: [`n-queens.js`](n-queens.js) ·
API: `nQueensSolutions(n)` → list of column lists, `nQueensCount(n)` → number

## How it works
1. Every row holds exactly one queen, so a solution is a list `columns[row]`.
2. Fill rows top to bottom. In row `r` try columns `0..n-1`; skip a column if it is attacked.
3. A queen at `(r, c)` attacks its column `c`, the diagonal where `r - c` is constant and the
   anti-diagonal where `r + c` is constant. Three boolean arrays answer "attacked?" in O(1).
4. Place the queen, mark the three arrays, recurse into the next row, then **undo** both.
5. Reaching row `n` means a full solution: record a copy.

Because each row tries columns in increasing order, solutions come out lexicographically sorted:
for `n = 4`, `[[1, 3, 0, 2], [2, 0, 3, 1]]`.

## Complexity
| | time | space |
|---|---|---|
| search | O(n!) worst case | O(n) + output |

Counts for n = 0..8: 1, 1, 0, 0, 2, 10, 4, 40, 92.

## When to use it
- The classic introduction to backtracking and constraint propagation.
- The same skeleton solves scheduling/placement puzzles with "at most one per line" rules.
- For very large `n` where any single solution is enough, constructive formulas or local search
  (min-conflicts) are far faster.

## Usage
```js
import { nQueensSolutions, nQueensCount } from './n-queens.js';

nQueensSolutions(4);   // [[1, 3, 0, 2], [2, 0, 3, 1]]
nQueensCount(8);       // 92
nQueensSolutions(0);   // [[]] (one way to place zero queens)
nQueensCount(-1);      // throws RangeError
```

## Common mistakes
- Checking only one diagonal direction.
- Forgetting to undo the marks, so later branches see ghost queens.
- Storing the live `columns` array instead of a copy: every stored solution ends up empty.
- Returning a partial board for `n = 2` or `n = 3`, which have no solution.

## How to run
`n-queens.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/backtracking/nqueens/n-queens.js
```

## Related lessons
[sudokusolver](../sudokusolver/README.md), [permutations](../permutations/README.md)
(a solution is a permutation of columns), [ratinamaze](../ratinamaze/README.md).
