# Searching (Go)

Every algorithm sits in its own folder (one Go package each) with code, unit
tests, a runnable example and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Linear search | [`linearsearch/`](linearsearch/README.md) | check every element, works on unsorted data | O(n) | O(1) |
| Binary search | [`binarysearch/`](binarysearch/README.md) | `BinarySearch` (leftmost), `LowerBound`, `SearchRotated` on sorted data | O(log n) | O(1) |
| Jump search | `jumpsearch/` | coming | | |
| Interpolation search | `interpolationsearch/` | coming | | |
| Exponential search | `exponentialsearch/` | coming | | |
| Ternary search | `ternarysearch/` | coming | | |
| Binary search on the answer | [`binarysearchonanswer/`](binarysearchonanswer/README.md) | search a range of answers for where a predicate flips (`IntSqrt`) | O(log range) | O(1) |
