# Backtracking (Rust)

Build a solution one choice at a time and undo the last choice as soon as it cannot lead to a valid answer.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `nqueens/` | N-Queens | place n queens so that none attack each other | O(n!) | coming |
| `sudokusolver/` | Sudoku solver | fill a 9x9 grid cell by cell, backing up on a conflict | exponential, fast in practice | coming |
| `permutations/` | Permutations | every ordering of n items | O(n · n!) | coming |
| `subsets/` | Subsets | every subset (the power set) of n items | O(n · 2ⁿ) | coming |
| `ratinamaze/` | Rat in a maze | find a path through a grid of open and blocked cells | O(4^(rows·cols)) worst case | coming |
