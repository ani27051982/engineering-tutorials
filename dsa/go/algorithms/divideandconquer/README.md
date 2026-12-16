# Divide and conquer (Go)

Split the problem into independent smaller parts, solve them recursively
and combine the answers. The running time follows the recurrence
`T(n) = a T(n/b) + f(n)` (master theorem): the cleverness is usually in a
cheap *combine* step or in needing fewer sub-problems. Each algorithm is its
own package with code, unit tests, a runnable `example_test.go` and a README.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Merge sort, framed as inversion counting | [`mergesort/`](mergesort/README.md) | sorted copy plus the number of pairs i < j with a[i] > a[j] | O(n log n) | O(n) |
| Quickselect (k-th smallest) | [`quickselect/`](quickselect/README.md) | 1-based k-th smallest, Lomuto partition, one side only | O(n) avg, O(n^2) worst | O(n) |
| Closest pair of points | [`closestpair/`](closestpair/README.md) | squared distance of the closest two points, strip check | O(n log^2 n) as written, O(n log n) classic | O(n) |
| Strassen matrix multiplication | [`strassen/`](strassen/README.md) | integer product with 7 recursive products, padded to a power of two | O(n^2.81) | O(n^2) |
