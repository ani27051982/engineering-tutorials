# Searching

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Linear search | [linearsearch](linearsearch/README.md) | scan until found; works on unsorted data | O(n) | O(1) |
| Binary search | [binarysearch](binarysearch/README.md) | leftmost `binarySearch`, `lowerBound`, `searchRotated` | O(log n) | O(1) |
| Jump search | [jumpsearch](jumpsearch/README.md) | jump by sqrt(n) blocks, then scan | O(sqrt n) | O(1) |
| Interpolation search | [interpolationsearch](interpolationsearch/README.md) | probe where the value should be | O(log log n) avg, O(n) worst | O(1) |
| Exponential search | [exponentialsearch](exponentialsearch/README.md) | double the bound, then binary search | O(log i) | O(1) |
| Ternary search | [ternarysearch](ternarysearch/README.md) | peak of a strictly unimodal array | O(log n) | O(1) |
| Binary search on the answer | [binarysearchonanswer](binarysearchonanswer/README.md) | monotonic predicate over a range; `integerSqrt`, `shipWithinDays`, `minEatingSpeed` | O(log range) predicate calls | O(1) |

## The one convention
Every search on a plain sorted array uses the half-open interval `[lo, hi)` and
`while (lo < hi)`. Invariant: everything left of `lo` is `< t`, everything from
`hi` on is `>= t`.

All sorted-array searches (`binarySearch`, `jumpSearch`, `interpolationSearch`,
`exponentialSearch`) return the **leftmost** index of the target, or -1, so they
can be swapped for one another and checked against each other.
