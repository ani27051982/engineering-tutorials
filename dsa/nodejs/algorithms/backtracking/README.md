# Backtracking

Depth-first search over partial solutions: extend a candidate, recurse, undo, and prune branches that cannot succeed.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| N-Queens | `nqueens/` (coming) | place one queen per row, prune attacked columns and diagonals | O(n!) | O(n) |
| Sudoku solver | `sudokusolver/` (coming) | fill empty cells, backtrack on conflicts | O(9^m) worst (m empty cells) | O(m) |
| Permutations | `permutations/` (coming) | choose each unused element in turn | O(n * n!) | O(n) |
| Subsets | `subsets/` (coming) | include / exclude each element | O(n * 2^n) | O(n) |
| Rat in a maze | `ratinamaze/` (coming) | DFS over open cells, mark and unmark the path | O(4^(rows*cols)) worst | O(rows*cols) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
