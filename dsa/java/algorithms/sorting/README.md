# Sorting

Algorithms that put a list in ascending order. Every sort here has the same contract: it takes a
`List<T>` of non-null `Comparable` values and returns a **new** ascending list without modifying
its input, so the algorithms can be compared on the same data. Each algorithm lives in its own
folder (`algorithms.sorting.<folder>.<Class>`).

| Folder | Summary | Time (best / avg / worst) | Extra space | Stable | Status |
|---|---|---|---|---|---|
| [insertionsort](insertionsort/README.md) | grow a sorted prefix by shifting | O(n) / O(n²) / O(n²) | O(1) | yes | done |
| [mergesort](mergesort/README.md) | split, sort halves, merge | O(n log n) all cases | O(n) | yes | done |
| [quicksort](quicksort/README.md) | median-of-three pivot, 3-way partition, O(log n) stack | O(n) / O(n log n) / O(n²) | O(log n) | no | done |
| [heapsort](heapsort/README.md) | build a max-heap, extract the max n times | O(n log n) all cases | O(1) | no | done |
| bubblesort | swap adjacent out-of-order pairs | O(n) / O(n²) / O(n²) | O(1) | yes | coming |
| selectionsort | repeatedly select the minimum | O(n²) all cases | O(1) | no | coming |
| countingsort | count occurrences of small integer keys | O(n + k) | O(n + k) | yes | coming |
| radixsort | counting sort digit by digit | O(d · (n + b)) | O(n + b) | yes | coming |
| bucketsort | scatter into buckets, sort each | O(n) avg / O(n²) worst | O(n + k) | yes | coming |
| shellsort | insertion sort over shrinking gaps | depends on gaps, ~O(n^1.3) | O(1) | no | coming |
| timsort | natural runs + insertion sort + merging | O(n) / O(n log n) / O(n log n) | O(n) | yes | coming |

**Stable** means equal elements keep their original relative order, which matters when you
sort records by one key after another.

Tests: unit tests per sort in `tests/unit/algorithms/sorting/<folder>/` (sharing the assertions
in `tests/unit/algorithms/sorting/SortingContract.java`), the shared `sorting.json` fixture in
`tests/regression/algorithms/`, and sorted output fed to binary search in
`tests/integration/AlgorithmsSortingSearchingTest.java`.
