# Divide and conquer (Rust)

Split the problem into independent smaller parts, solve them recursively, combine the answers.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `mergesort/` | Merge sort, counting inversions | merge sort framed as divide and conquer; counts inversions while merging | O(n log n) | coming |
| `quickselect/` | Quickselect | k-th smallest element by partitioning and recursing into one side | O(n) average, O(n²) worst | coming |
| `closestpair/` | Closest pair of points | smallest distance between two points in the plane | O(n log n) | coming |
| `strassen/` | Strassen matrix multiplication | multiply matrices with 7 recursive products instead of 8 | O(n^2.81) | coming |
