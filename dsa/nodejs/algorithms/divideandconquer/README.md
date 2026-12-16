# Divide and conquer

Split the problem into independent sub-problems, solve them recursively and combine the results.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Merge sort (inversion counting) | `mergesort/` (coming) | count inversions while merging | O(n log n) | O(n) |
| Quickselect | `quickselect/` (coming) | k-th smallest by partitioning one side | O(n) avg, O(n^2) worst | O(1) extra |
| Closest pair of points | `closestpair/` (coming) | split by x, check a strip of width d | O(n log n) | O(n) |
| Strassen matrix multiplication | `strassen/` (coming) | 7 recursive products instead of 8 | O(n^2.81) | O(n^2) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
