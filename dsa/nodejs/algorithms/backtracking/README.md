# Backtracking

Depth-first search over partial solutions: extend a candidate, recurse, undo, and prune
branches that cannot succeed. Every lesson here follows the same three-line heart:
**choose** (mark/push), **explore** (recurse), **un-choose** (unmark/pop), and records a
*copy* of the partial solution whenever it is complete.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| N-Queens | [nqueens](nqueens/README.md) | one queen per row, column/diagonal flags; solutions in lexicographic order | O(n!) | O(n) |
| Sudoku solver | [sudokusolver](sudokusolver/README.md) | empty cells row-major, digits 1..9, backtrack on conflicts | O(9^m) worst (m empty cells) | O(m) |
| Permutations | [permutations](permutations/README.md) | choose each unused position in turn | O(n · n!) | O(n) |
| Subsets | [subsets](subsets/README.md) | pre-order: emit, then extend with each later element | O(n · 2^n) | O(n) |
| Rat in a maze | [ratinamaze](ratinamaze/README.md) | DFS over open cells in D, L, R, U order; mark and unmark | O(4^(rows·cols)) worst | O(rows·cols) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
