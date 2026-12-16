# Searching (Rust)

Every search lives in its own folder with a `mod.rs` and a `README.md`. "Not found" is `None`
(the shared fixtures write it as `-1`), and every search over sorted input returns the
**leftmost** index when the target occurs more than once.

| Folder | Functions | One-line summary | Time | Status |
|---|---|---|---|---|
| [`linearsearch/`](linearsearch/README.md) | `linear_search` | check every element left to right; works unsorted | O(n) | built |
| [`binarysearch/`](binarysearch/README.md) | `binary_search` (leftmost), `lower_bound`, `search_rotated` | halve a sorted range each step | O(log n) | built |
| [`jumpsearch/`](jumpsearch/README.md) | `jump_search` | jump √n ahead while the block's last element is smaller, then scan one block | O(√n) | built |
| [`interpolationsearch/`](interpolationsearch/README.md) | `interpolation_search` | guess the position from the value on uniform data | O(log log n) avg, O(n) worst | built |
| [`exponentialsearch/`](exponentialsearch/README.md) | `exponential_search` | double the bound until it passes the target, then `lower_bound` | O(log i) | built |
| [`ternarysearch/`](ternarysearch/README.md) | `ternary_search` | find the peak of a strictly unimodal list by discarding thirds | O(log n) | built |
| [`binarysearchonanswer/`](binarysearchonanswer/README.md) | `integer_sqrt`, `ship_within_days`, `min_eating_speed` | binary search over the range of answers of a monotonic yes/no question | O(log range) checks | built |

## The one rule behind every binary search here

The binary searches use a **half-open interval** `[lo, hi)` wherever they can: loop while it is
non-empty (`lo < hi`), compute `mid = lo + (hi − lo) / 2` (no overflow), and make every branch
strictly shrink the interval. Mixing closed and half-open intervals is where most off-by-one bugs
come from. Interpolation and ternary search follow their textbook closed-interval forms and say
so in their docs; exponential search reuses `lower_bound` for its second phase, and jump search
reuses `integer_sqrt` for its block size.

## Picking one

* Unsorted data, or only a few lookups: linear search.
* Sorted array: binary search. Uniformly spread numeric keys and expensive probes: interpolation
  search. Answer probably near the front, or unknown length: exponential search. Forward-only
  access: jump search.
* "Smallest x such that …" or "largest x such that …": binary search on the answer.
* Peak of a unimodal sequence or function: ternary search.
