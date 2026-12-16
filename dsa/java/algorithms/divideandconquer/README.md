# Divide and conquer

Split the problem into independent smaller problems, solve them recursively, and combine the answers. The running time follows from the recurrence (master theorem): T(n) = 2T(n/2) + O(n) is O(n log n), T(n) = 7T(n/2) + O(n²) is O(n^2.81). Each algorithm lives in its own folder (`algorithms.divideandconquer.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [mergesort](mergesort/README.md) | `MergeSortInversions` | merge sort that counts inversions during the merge | O(n log n) | O(n) | done |
| [quickselect](quickselect/README.md) | `QuickSelect` | k-th smallest (1-based) by partitioning, one side only | O(n) avg, O(n²) worst | O(n) copy | done |
| [closestpair](closestpair/README.md) | `ClosestPair` | squared distance of the closest pair of points | O(n log n) | O(n) | done |
| [strassen](strassen/README.md) | `Strassen` | matrix multiplication with 7 recursive products | O(n^2.81) | O(n²) | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/divideandconquer/<folder>/`; the `divideandconquer.json` fixture in `tests/regression/algorithms/DivideAndConquerFixturesTest.java`; named bug regressions in `tests/regression/algorithms/DivideAndConquerNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
