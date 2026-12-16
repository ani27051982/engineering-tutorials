# Divide and conquer (Rust)

Split the problem into independent smaller parts, solve them recursively, combine the answers. The
running time follows from the recurrence `T(n) = a·T(n/b) + f(n)` (the master theorem): merge sort
and closest pair are `2T(n/2) + O(n) = O(n log n)`, Strassen is `7T(n/2) + O(n²) = O(n^2.81)`.
Quickselect recurses into only one part, which is why it is linear on average.

Every algorithm has its own folder (`<algorithm>/mod.rs` + `README.md`), declared with
`pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Functions | What it does | Time | Status |
|---|---|---|---|---|
| [`mergesort/`](mergesort/README.md) | `merge_sort_count_inversions` | merge sort framed as divide and conquer; counts inversions while merging | O(n log n) | built |
| [`quickselect/`](quickselect/README.md) | `quickselect` | k-th smallest element (k 1-based) by partitioning and keeping one side | O(n) average, O(n²) worst | built |
| [`closestpair/`](closestpair/README.md) | `closest_pair` | smallest squared distance between two points in the plane | O(n log n) | built |
| [`strassen/`](strassen/README.md) | `strassen`, `naive_multiply` | multiply matrices with 7 recursive products instead of 8 | O(n^2.81) | built |
