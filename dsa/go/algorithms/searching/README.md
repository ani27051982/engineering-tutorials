# Searching (Go)

Every algorithm sits in its own folder (one Go package each) with code, unit
tests, a runnable example and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Linear search | [`linearsearch/`](linearsearch/README.md) | check every element, works on unsorted data | O(n) | O(1) |
| Binary search | [`binarysearch/`](binarysearch/README.md) | `BinarySearch` (leftmost), `LowerBound`, `SearchRotated` on sorted data | O(log n) | O(1) |
| Jump search | [`jumpsearch/`](jumpsearch/README.md) | jump blocks of sqrt(n), then scan one block; leftmost or -1 | O(sqrt n) | O(1) |
| Interpolation search | [`interpolationsearch/`](interpolationsearch/README.md) | probe where the value should be on uniform data; leftmost or -1 | O(log log n) expected, O(n) worst | O(1) |
| Exponential search | [`exponentialsearch/`](exponentialsearch/README.md) | double a bound, then lower bound inside it; leftmost or -1 | O(log i) | O(1) |
| Ternary search | [`ternarysearch/`](ternarysearch/README.md) | index of the peak of a strictly unimodal slice | O(log n) | O(1) |
| Binary search on the answer | [`binarysearchonanswer/`](binarysearchonanswer/README.md) | search a range of answers for where a predicate flips (`IntSqrt`, `ShipWithinDays`, `MinEatingSpeed`) | O(log range) checks | O(1) |

All the sorted-slice searches (`BinarySearch`, `JumpSearch`,
`InterpolationSearch`, `ExponentialSearch`) return the **leftmost** index of
the target, or -1, so they are interchangeable on sorted input with
duplicates.

## Which one?

| Situation | Pick |
|---|---|
| Unsorted data, or searched once | linear search |
| Sorted slice in memory | binary search (`slices.BinarySearch` in real Go code) |
| Sorted, uniformly spread numbers, expensive probes | interpolation search |
| Huge or unbounded sorted sequence, target near the front | exponential search |
| Moving backwards is expensive | jump search |
| Peak of a unimodal sequence | ternary search |
| "Smallest value that is enough" | binary search on the answer |
