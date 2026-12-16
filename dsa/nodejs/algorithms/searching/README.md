# Searching

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Linear search | [linearsearch](linearsearch/README.md) | scan until found; works on unsorted data | O(n) | O(1) |
| Binary search | [binarysearch](binarysearch/README.md) | leftmost `binarySearch`, `lowerBound`, `searchRotated` | O(log n) | O(1) |
| Jump search | `jumpsearch/` (coming) | jump by sqrt(n) blocks, then scan | O(sqrt n) | O(1) |
| Interpolation search | `interpolationsearch/` (coming) | probe where the value should be | O(log log n) avg, O(n) worst | O(1) |
| Exponential search | `exponentialsearch/` (coming) | double the bound, then binary search | O(log i) | O(1) |
| Ternary search | `ternarysearch/` (coming) | extremum of a unimodal function | O(log n) | O(1) |
| Binary search on the answer | [binarysearchonanswer](binarysearchonanswer/README.md) | monotonic predicate over a range; `integerSqrt` | O(log range) | O(1) |

## The one convention
Every search on a plain sorted array uses the half-open interval `[lo, hi)` and
`while (lo < hi)`. Invariant: everything left of `lo` is `< t`, everything from
`hi` on is `>= t`.
