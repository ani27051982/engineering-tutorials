# Data structures and algorithms in Java

Small, fully documented Java lessons with unit tests, plus integration tests that combine lessons
and regression tests that replay the golden cases shared by all six languages in this repo (see
[`CONTRIBUTING.md`](../../CONTRIBUTING.md)). Data structures live in `datastructures/<topic>/`;
every algorithm has its own folder `algorithms/<category>/<algorithm>/`.

## Layout
Folders marked *coming* are planned (see the catalogue) but not built yet in Java.
```
dsa/java/
├── pom.xml                         Maven build (sources = these folders, tests = tests/)
├── Makefile                        test-unit | test-integration | test-regression | test
├── datastructures/
│   ├── array/                      DynamicArray
│   ├── linkedlist/                 SinglyLinkedList            (doubly, circular: coming)
│   ├── stack/                      ArrayStack
│   ├── queue/                      CircularQueue               (deque: coming)
│   ├── binarysearchtree/           BinarySearchTree
│   ├── hashtable/                  coming
│   ├── heap/                       coming
│   ├── binarytree/                 coming
│   ├── balancedtree/               coming
│   ├── trie/                       coming
│   ├── graph/                      coming
│   ├── disjointset/                coming
│   ├── rangequery/                 coming
│   ├── string/                     coming
│   └── matrix/                     coming
├── algorithms/
│   ├── graphutil/                  GraphUtil: edge list -> adjacency lists (support, not a lesson)
│   ├── sorting/                    insertionsort, mergesort, quicksort, heapsort
│   │                               (bubble, selection, counting, radix, bucket, shell, tim: coming)
│   ├── searching/                  linearsearch, binarysearch, binarysearchonanswer
│   │                               (jump, interpolation, exponential, ternary: coming)
│   ├── graphtraversal/             bfs, dfs   (cycledetection, connectedcomponents, bipartitecheck: coming)
│   ├── shortestpath/               dijkstra   (bellmanford, floydwarshall, astar: coming)
│   ├── minimumspanningtree/        coming     (kruskal, prim)
│   ├── graphordering/              topologicalsortkahn   (topologicalsortdfs, kosaraju, tarjan: coming)
│   ├── dynamicprogramming/         fibonacci, coinchange, longestcommonsubsequence, knapsack
│   │                               (longestincreasingsubsequence, editdistance, matrixchainmultiplication: coming)
│   ├── greedy/                     coming     (activityselection, fractionalknapsack, huffmancoding, jobsequencing)
│   ├── backtracking/               coming     (nqueens, sudokusolver, permutations, subsets, ratinamaze)
│   ├── divideandconquer/           coming     (mergesort, quickselect, closestpair, strassen)
│   ├── twopointers/                pairsum, removeduplicates, validpalindrome, containerwithmostwater
│   │                               (threesum: coming)
│   ├── slidingwindow/              coming     (maxsumsubarray, longestsubstringwithoutrepeats, minimumwindowsubstring)
│   ├── stringmatching/             coming     (naive, kmp, rabinkarp, zalgorithm, manacher)
│   ├── bitmanipulation/            coming     (countsetbits, poweroftwo, singlenumber, bitmasksubsets)
│   └── math/                       coming     (gcdlcm, sieve, fastpower, modularinverse)
└── tests/
    ├── unit/                       @Tag("unit"), one test class per lesson
    │   ├── datastructures/<topic>/<Class>Test.java
    │   └── algorithms/<category>/<algorithm>/<Class>Test.java
    │       (+ sorting/SortingContract.java: shared sorting assertions, not a test)
    ├── integration/                @Tag("integration"), one class per scenario, named <Area><Scenario>Test
    └── regression/                 @Tag("regression")
        ├── support/Fixtures.java   the one shared helper: fixture loader + op-script replayer
        ├── datastructures/         <Topic>FixturesTest per fixture file + DatastructuresNamedBugsTest
        └── algorithms/             <Category>FixturesTest per fixture file + AlgorithmsNamedBugsTest
```
Every lesson folder has a `README.md` (what it is, how it works step by step, complexity, when to
use it, usage, common mistakes); every category folder has a `README.md` indexing its algorithms.

## Lessons
| Area | Lesson | Class | Key idea |
|---|---|---|---|
| Data structures | [array](datastructures/array/README.md) | `DynamicArray<T>` | doubling gives amortised O(1) push |
| | [linkedlist](datastructures/linkedlist/README.md) | `SinglyLinkedList<T>` | head + tail pointers, in-place reverse |
| | [stack](datastructures/stack/README.md) | `ArrayStack<T>` | LIFO on the end of an array |
| | [queue](datastructures/queue/README.md) | `CircularQueue<T>` | ring buffer, unroll on grow |
| | [binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree<T>` | BST property, successor delete |
| [Sorting](algorithms/sorting/README.md) | [insertionsort](algorithms/sorting/insertionsort/README.md) | `InsertionSort` | grow a sorted prefix |
| | [mergesort](algorithms/sorting/mergesort/README.md) | `MergeSort` | split, sort, merge; stable |
| | [quicksort](algorithms/sorting/quicksort/README.md) | `QuickSort` | median-of-three, 3-way partition, O(log n) stack |
| | [heapsort](algorithms/sorting/heapsort/README.md) | `HeapSort` | max-heap in place |
| [Searching](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md) | `LinearSearch` | works on unsorted data |
| | [binarysearch](algorithms/searching/binarysearch/README.md) | `BinarySearch` | lower bound as the one true binary search |
| | [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | `BinarySearchOnAnswer` | search a monotonic predicate |
| [Graph traversal](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md) | `BreadthFirstSearch` | FIFO, level by level |
| | [dfs](algorithms/graphtraversal/dfs/README.md) | `DepthFirstSearch` | recursive pre-order |
| [Shortest path](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md) | `Dijkstra` | binary heap, lazy deletion |
| [Graph ordering](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | `TopologicalSortKahn` | peel off in-degree 0 |
| [Dynamic programming](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md) | `Fibonacci` | memoisation vs tabulation |
| | [coinchange](algorithms/dynamicprogramming/coinchange/README.md) | `CoinChange` | min over last coin |
| | [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md) | `LongestCommonSubsequence` | 2-D table over prefixes |
| | [knapsack](algorithms/dynamicprogramming/knapsack/README.md) | `Knapsack` | capacity loop runs downwards |
| [Two pointers](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md) | `PairSum` | discard from both ends |
| | [removeduplicates](algorithms/twopointers/removeduplicates/README.md) | `RemoveDuplicates` | slow write, fast read |
| | [validpalindrome](algorithms/twopointers/validpalindrome/README.md) | `ValidPalindrome` | inward, skip non-alphanumerics |
| | [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | `ContainerWithMostWater` | move the shorter line |

Category READMEs for the categories with nothing built yet: [greedy](algorithms/greedy/README.md),
[backtracking](algorithms/backtracking/README.md), [divideandconquer](algorithms/divideandconquer/README.md),
[slidingwindow](algorithms/slidingwindow/README.md), [stringmatching](algorithms/stringmatching/README.md),
[bitmanipulation](algorithms/bitmanipulation/README.md), [math](algorithms/math/README.md),
[minimumspanningtree](algorithms/minimumspanningtree/README.md).

## Prerequisites
- JDK 21
- Maven 3.9+ (downloads JUnit Jupiter 5.11 and Jackson on first run; Jackson is test-scope only
  and is used just to read the JSON fixtures)
- `make`

## Running the tests
```bash
make test-unit          # mvn -q -B test -Dgroups=unit
make test-integration   # mvn -q -B test -Dgroups=integration
make test-regression    # mvn -q -B test -Dgroups=regression
make test               # all three suites in one run
make test MVN_FLAGS=-B  # same, but print Maven's per-class "Tests run" summary
make clean              # remove target/
```
`-q` keeps Maven quiet on success; failures are always printed. Run a single class with
`mvn test -Dtest=DijkstraTest` or a single method with
`mvn test -Dtest='DepthFirstSearchTest#dfsGoesDeepFirst'`.

What each suite covers:
- **Unit**: each lesson alone, including edge cases (empty, one element, duplicates) and every
  error path. The sorting lessons share their contract checks through `SortingContract`.
- **Integration**: sorted output fed to binary search; BST in-order vs merge sort vs
  `removeDuplicates`; BFS/DFS/Dijkstra reachability on random graphs (BFS runs on the tutorial
  queue); queue reversed with the stack; linked list → dynamic array → merge sort round trip;
  coin change and knapsack checked against brute force on seeded random inputs.
- **Regression**: every case in the shared files under `../fixtures/regression/datastructures/`
  and `../fixtures/regression/algorithms/` (one test class per file; `sorting.json` runs against
  every sort), plus named tests such as `quickSortOnLargeSortedInputDoesNotOverflowStack`,
  `queueWrapThenGrowKeepsFifoOrder` and `bstRemoveRootWithTwoChildrenUsesInorderSuccessor`.

## Adding a lesson
Adding a lesson only **adds** files. Nothing central has to change: Maven compiles every `.java`
file under this folder (except `tests/` and `target/`), and Surefire runs every class whose name
ends in `Test` under `tests/`, selected by its tag.

| What | Where (example: `algorithms/searching/jumpsearch`) |
|---|---|
| Code | `algorithms/<category>/<algorithm>/<Class>.java`, package `algorithms.<category>.<algorithm>` (e.g. `algorithms.searching.jumpsearch.JumpSearch`). Data structures: `datastructures/<topic>/<Class>.java`, package `datastructures.<topic>`; a variant (doubly linked list, deque) is another file in the same topic folder. Algorithms are `public final` classes with a private constructor and static methods named like the fixture keys in camelCase (`jump_search` → `jumpSearch`). |
| Lesson README | `README.md` next to the code: what it is, how it works step by step, complexity, when to use it, usage snippet, common mistakes. |
| Category index | change the row in `algorithms/<category>/README.md` from *coming* to a link (only the owner of that category edits it). |
| Unit test | `tests/unit/algorithms/<category>/<algorithm>/<Class>Test.java`, package `unit.algorithms.<category>.<algorithm>`, `@Tag("unit")`. Data structures: `tests/unit/datastructures/<topic>/<Class>Test.java`. New sorts call `unit.algorithms.sorting.SortingContract` (`assertHandlesEdgeCases`, `assertMatchesCollectionsSortOnRandomInput`, `assertDoesNotMutateInput`, `assertStable`, `assertSortsStrings`) with a method reference. |
| Integration test | `tests/integration/<Area><Scenario>Test.java`, package `integration`, `@Tag("integration")`, where `<Area>` is `Algorithms` or `Datastructures` (e.g. `AlgorithmsMinimumSpanningTreeUnionFindTest`). One scenario per file. |
| Regression: fixtures | `tests/regression/<area>/<Name>FixturesTest.java`, package `regression.<area>`, `@Tag("regression")`. Use `regression.support.Fixtures`: `load("algorithms/<category>.json")` (path relative to `dsa/fixtures/regression`), `each(array)`, `ints`, `intArray`, `intMatrix` (edge lists), `assertJsonEquals`, `scriptTests("datastructures/<topic>.json", () -> opsMap)` for operation scripts, `runScript(case, opsMap)`, and `sortingTests("bubbleSort", BubbleSort::bubbleSort)` to run every `sorting.json` case against a new sort. |
| Regression: named bugs | `tests/regression/<area>/<Lesson>NamedBugsTest.java`, one method per bug, Javadoc says what the broken version did. |

Class names must be unique within a package (several lessons add classes to `integration` and
`regression.<area>`), so name test classes after the lesson. Helper classes in `tests/` must
**not** end in `Test`.

Files a lesson must **not** need to edit: `pom.xml`, `Makefile`, this `README.md`,
`tests/regression/support/Fixtures.java`, `tests/unit/algorithms/sorting/SortingContract.java`,
`algorithms/graphutil/GraphUtil.java`, the existing `*FixturesTest` / `*NamedBugsTest` classes
(including `SortingFixturesTest`, which covers only the sorts that existed before the expansion),
and any other lesson's code, README or tests. Graph lessons take plain inputs
`(int n, int[][] edges, boolean directed, int source)` and call
`GraphUtil.adjacencyLists(n, edges, directed)` and `GraphUtil.checkVertex(n, v)`.

## Java-specific notes
- **Why the sources are not under `src/main/java`**: every language in this repo has the same
  visible tree (`datastructures/array`, `algorithms/sorting/mergesort`, ...). The POM points
  `<sourceDirectory>` at this folder and excludes `tests/**` and `target/**`; package names match
  the folders (`datastructures.array`, `algorithms.sorting.mergesort`). Tests live under `tests/`
  with packages `unit.*`, `integration.*`, `regression.*`.
- **Suites are JUnit 5 tags**, not separate source trees: each test class carries
  `@Tag("unit")`, `@Tag("integration")` or `@Tag("regression")`, and Surefire selects them with
  `-Dgroups=...`.
- **The lesson code compiles with `-Xlint:all -Xdoclint:all/protected -Werror`**, so a missing
  Javadoc on any public type or method breaks the build.
- **Errors are unchecked exceptions**, matching the JDK collections: bad indices and unknown
  vertices throw `IndexOutOfBoundsException`, reading from an empty structure throws
  `NoSuchElementException`, invalid arguments (negative counts, negative Dijkstra weights) throw
  `IllegalArgumentException`. In the fixtures such a failure is the `"error"` value.
- **Generics**: the data structures and the sorting/searching helpers are generic
  (`T extends Comparable<? super T>` where ordering is needed). Fixture operation names are
  snake_case and map to camelCase (`index_of` → `indexOf`).
- **Graph inputs** are `int n` and `int[][] edges` (rows `{u, v}` or `{u, v, w}`), the closest
  Java equivalent of the shared fixtures' `[[u, v], ...]` lists.
- **Fixture paths**: Surefire runs with this folder as the working directory, and
  `Fixtures.load` resolves its argument against `../fixtures/regression/`.
- The classes are teaching versions; for real code use `ArrayList`, `ArrayDeque`, `TreeMap`,
  `List.sort` and `Collections.binarySearch`.
