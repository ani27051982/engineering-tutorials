# Backtracking (Rust)

Build a solution one choice at a time and undo the last choice as soon as it cannot lead to a valid
answer. Every lesson has the same shape: **choose** (mark), **explore** (recurse), **unchoose**
(unmark). The order in which choices are tried fixes the order of the output, which the contract
pins down so every language returns the same lists.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Functions | What it does | Time | Status |
|---|---|---|---|---|
| [`nqueens/`](nqueens/README.md) | `n_queens_solutions`, `n_queens_count` | place n queens so that none attack each other | O(n!) | built |
| [`sudokusolver/`](sudokusolver/README.md) | `sudoku_solve`, `parse_grid` | fill a 9x9 grid cell by cell, backing up on a conflict | exponential, fast in practice | built |
| [`permutations/`](permutations/README.md) | `permutations` | every ordering of n items | O(n · n!) | built |
| [`subsets/`](subsets/README.md) | `subsets` | every subset (the power set) of n items, in pre-order | O(n · 2ⁿ) | built |
| [`ratinamaze/`](ratinamaze/README.md) | `rat_in_maze` | every simple path through a grid of open and blocked cells | O(4^(rows·cols)) worst case | built |
