# Searching

Algorithms that find a value (or the position where it would go) in a sequence, plus the
"binary search on the answer" technique. Each algorithm lives in its own folder
(`algorithms.searching.<folder>.<Class>`).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [linearsearch](linearsearch/README.md) | scan left to right; works on unsorted data | O(n) | O(1) | done |
| [binarysearch](binarysearch/README.md) | `binarySearch` (leftmost), `lowerBound`, `searchRotated` | O(log n) | O(1) | done |
| [binarysearchonanswer](binarysearchonanswer/README.md) | binary search over candidate answers; `integerSquareRoot` | O(log range) | O(1) | done (more examples coming) |
| jumpsearch | jump √n ahead, then scan back | O(√n) | O(1) | coming |
| interpolationsearch | guess the position from the value | O(log log n) avg, O(n) worst | O(1) | coming |
| exponentialsearch | double the bound, then binary search | O(log i) | O(1) | coming |
| ternarysearch | find the peak of a unimodal function | O(log n) | O(1) | coming |

All searches on sorted data expect **ascending** order and return `-1` when the target is absent.

Tests: `tests/unit/algorithms/searching/<folder>/`, the `searching.json` fixture in
`tests/regression/algorithms/SearchingFixturesTest.java`, and sorted output fed to binary search
in `tests/integration/AlgorithmsSortingSearchingTest.java`.
