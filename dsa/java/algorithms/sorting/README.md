# Sorting

Algorithms that put a list in ascending order. Every sort here has the same contract: it returns a
**new** ascending list and never modifies its input, so the algorithms can be compared on the same
data. The comparison sorts take a `List<T>` of non-null `Comparable` values; the integer-key sorts
(counting, radix, bucket) take a `List<Integer>`, and also offer an `...ByKey(list, keyFunction)`
version that sorts any objects by an integer key. Each algorithm lives in its own folder
(`algorithms.sorting.<folder>.<Class>`).

| Folder | Summary | Time (best / avg / worst) | Extra space | Stable | Status |
|---|---|---|---|---|---|
| [bubblesort](bubblesort/README.md) | swap adjacent out-of-order pairs; stop after a pass with no swap | O(n) / O(n²) / O(n²) | O(1) | yes | done |
| [selectionsort](selectionsort/README.md) | repeatedly select the minimum; at most n − 1 swaps | O(n²) all cases | O(1) | no | done |
| [insertionsort](insertionsort/README.md) | grow a sorted prefix by shifting | O(n) / O(n²) / O(n²) | O(1) | yes | done |
| [mergesort](mergesort/README.md) | split, sort halves, merge | O(n log n) all cases | O(n) | yes | done |
| [quicksort](quicksort/README.md) | median-of-three pivot, 3-way partition, O(log n) stack | O(n) / O(n log n) / O(n²) | O(log n) | no | done |
| [heapsort](heapsort/README.md) | build a max-heap, extract the max n times | O(n log n) all cases | O(1) | no | done |
| [countingsort](countingsort/README.md) | count small integer keys, prefix sums, place right to left | O(n + k), k = key range | O(n + k) | yes | done |
| [radixsort](radixsort/README.md) | LSD base 10, a stable distribution per digit; negatives via a shift | O(d · (n + 10)) | O(n) | yes | done |
| [bucketsort](bucketsort/README.md) | n buckets over [min, max], insertion sort inside | O(n) expected / O(n²) worst | O(n) | yes | done |
| [shellsort](shellsort/README.md) | insertion sort over gaps n/2, n/4, ..., 1 | O(n log n) / about O(n^1.5) / O(n²) | O(1) | no | done |
| [timsort](timsort/README.md) | natural runs + binary insertion + balanced merging | O(n) / O(n log n) / O(n log n) | O(n) | yes | done |

**Stable** means equal elements keep their original relative order, which matters when you
sort records by one key after another.

**Which one?** In real code call `List.sort` (Timsort for objects) or `Arrays.sort` (dual-pivot
quicksort for primitives). Among these lessons: insertion sort for tiny or nearly sorted inputs,
merge sort or Timsort when stability matters, heap sort for O(n log n) with O(1) memory, counting
or radix sort for many integers with few digits, bucket sort for uniformly spread keys.

Tests: unit tests per sort in `tests/unit/algorithms/sorting/<folder>/` (the comparison sorts
share the assertions in `tests/unit/algorithms/sorting/SortingContract.java`); the shared
`sorting.json` fixture in `tests/regression/algorithms/SortingFixturesTest.java` (original cases,
older sorts) and `CoreSortingFixturesTest.java` (every sort on `extra_cases`,
`wide_range_cases` and `stability_cases`); named bugs in `CoreSortingNamedBugsTest.java`; all
eleven sorts compared in `tests/integration/AlgorithmsCoreAllSortsAgreeTest.java`, and sorted
output fed to binary search in `tests/integration/AlgorithmsSortingSearchingTest.java`.
