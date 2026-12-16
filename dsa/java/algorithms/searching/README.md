# Searching

Algorithms that find a value (or the position where it would go) in a sequence, plus the
"binary search on the answer" technique. Each algorithm lives in its own folder
(`algorithms.searching.<folder>.<Class>`).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [linearsearch](linearsearch/README.md) | scan left to right; works on unsorted data | O(n) | O(1) | done |
| [binarysearch](binarysearch/README.md) | `binarySearch` (leftmost), `lowerBound`, `searchRotated` | O(log n) | O(1) | done |
| [jumpsearch](jumpsearch/README.md) | jump √n ahead, then scan the block | O(√n) | O(1) | done |
| [interpolationsearch](interpolationsearch/README.md) | guess the position from the value | O(log log n) avg, O(n) worst | O(1) | done |
| [exponentialsearch](exponentialsearch/README.md) | double the bound, then binary search | O(log i) | O(1) | done |
| [ternarysearch](ternarysearch/README.md) | find the peak of a unimodal sequence | O(log n) | O(1) | done |
| [binarysearchonanswer](binarysearchonanswer/README.md) | binary search over candidate answers: `integerSquareRoot`, `shipWithinDays`, `minEatingSpeed` | O(log range) predicate checks | O(1) | done |

All searches on sorted data expect **ascending** order, return the **leftmost** index of the
target (duplicates allowed) and return `-1` when the target is absent.

Tests: `tests/unit/algorithms/searching/<folder>/`; the `searching.json` fixture in
`tests/regression/algorithms/SearchingFixturesTest.java` (original cases) and
`CoreSearchingFixturesTest.java` (every other key); named bugs in `CoreSearchingNamedBugsTest.java`;
`tests/integration/AlgorithmsCoreSortedSearchesAgreeTest.java` (every sorted search agrees with
binary search) and `AlgorithmsSortingSearchingTest.java` (sorted output fed to binary search).
