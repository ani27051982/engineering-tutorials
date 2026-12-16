# Divide and conquer

Split the problem into independent sub-problems of the same kind, solve them recursively and
combine the results. The running time follows a recurrence such as T(n) = a T(n/b) + f(n),
usually solved with the master theorem: merge sort is 2 T(n/2) + O(n) = O(n log n), Strassen is
7 T(n/2) + O(n^2) = O(n^2.81).

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Merge sort (inversion counting) | [mergesort](mergesort/README.md) | count cross pairs while merging; ties from the left | O(n log n) | O(n) |
| Quickselect | [quickselect](quickselect/README.md) | k-th smallest (1-based) by Lomuto partition, one side only | O(n) avg, O(n^2) worst | O(1) extra + copy |
| Closest pair of points | [closestpair](closestpair/README.md) | split by x, check the strip in y order; squared distance | O(n log n) | O(n) |
| Strassen matrix multiplication | [strassen](strassen/README.md) | 7 recursive products instead of 8, zero padding | O(n^2.81) | O(n^2) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
