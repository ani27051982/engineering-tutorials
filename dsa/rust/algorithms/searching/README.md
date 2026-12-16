# Searching (Rust)

Every search lives in its own folder with a `mod.rs` and a `README.md`. "Not found" is `None`
(the shared fixtures write it as `-1`).

| Folder | Functions | One-line summary | Time | Status |
|---|---|---|---|---|
| [`linearsearch/`](linearsearch/README.md) | `linear_search` | check every element left to right; works unsorted | O(n) | built |
| [`binarysearch/`](binarysearch/README.md) | `binary_search` (leftmost), `lower_bound`, `search_rotated` | halve a sorted range each step | O(log n) | built |
| `jumpsearch/` | | jump √n ahead, then scan back linearly | O(√n) | coming |
| `interpolationsearch/` | | guess the position from the value on uniform data | O(log log n) avg, O(n) worst | coming |
| `exponentialsearch/` | | double the bound until it passes the target, then binary search | O(log i) | coming |
| `ternarysearch/` | | split into thirds; also finds the peak of a unimodal function | O(log n) | coming |
| [`binarysearchonanswer/`](binarysearchonanswer/README.md) | `integer_sqrt` (more examples coming) | binary search over the range of answers of a monotonic yes/no question | O(log range) | built |

## The one rule behind every binary search here

All variants use a **half-open interval** `[lo, hi)`: loop while it is non-empty (`lo < hi`),
compute `mid = lo + (hi − lo) / 2` (no overflow), and make every branch strictly shrink the
interval. Mixing closed and half-open intervals is where most off-by-one bugs come from.
