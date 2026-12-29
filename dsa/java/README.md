# Data structures and algorithms in Java

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java--dsa-java.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java.yml)

Small, fully documented Java lessons with unit tests, plus integration tests that combine lessons
and regression tests that replay the golden cases shared by all six languages in this repo (see
[`CONTRIBUTING.md`](../../CONTRIBUTING.md)). Data structures live in `datastructures/<topic>/`;
every algorithm has its own folder `algorithms/<category>/<algorithm>/`.

## Layout
```
dsa/java/
├── pom.xml                         Maven build (sources = these folders, tests = tests/)
├── Makefile                        test-unit | test-integration | test-regression | test |
│                                   run CLASS=... | run-all
├── datastructures/
│   ├── array/                      DynamicArray
│   ├── linkedlist/                 CircularLinkedList, DoublyLinkedList, SinglyLinkedList
│   ├── stack/                      ArrayStack
│   ├── queue/                      CircularDeque, CircularQueue
│   ├── binarysearchtree/           BinarySearchTree
│   ├── hashtable/                  ChainingHashTable, LinearProbingHashTable
│   ├── heap/                       BinaryHeap, MaxHeap, MinHeap, StablePriorityQueue
│   ├── binarytree/                 BinaryTree
│   ├── balancedtree/               AvlTree, RedBlackTree
│   ├── trie/                       Trie
│   ├── graph/                      AdjacencyListGraph, AdjacencyMatrixGraph
│   ├── disjointset/                DisjointSet
│   ├── rangequery/                 FenwickTree, SegmentTree
│   ├── string/                     StringFunctions, TextBuilder
│   └── matrix/                     Matrix
├── algorithms/
│   ├── graphutil/                  GraphUtil (edge list -> adjacency lists), GraphInput, GraphGroups,
│   │                               UnionFind: support code, not lessons
│   ├── sorting/                    bubblesort, selectionsort, insertionsort, mergesort, quicksort,
│   │                               heapsort, countingsort, radixsort, bucketsort, shellsort,
│   │                               timsort
│   ├── searching/                  linearsearch, binarysearch, jumpsearch, interpolationsearch,
│   │                               exponentialsearch, ternarysearch, binarysearchonanswer
│   ├── graphtraversal/             bfs, dfs, cycledetection, connectedcomponents, bipartitecheck
│   ├── shortestpath/               dijkstra, bellmanford, floydwarshall, astar
│   ├── minimumspanningtree/        kruskal, prim
│   ├── graphordering/              topologicalsortkahn, topologicalsortdfs, kosaraju, tarjan
│   ├── dynamicprogramming/         fibonacci, knapsack, longestcommonsubsequence,
│   │                               longestincreasingsubsequence, editdistance, coinchange,
│   │                               matrixchainmultiplication
│   ├── greedy/                     activityselection, fractionalknapsack, huffmancoding,
│   │                               jobsequencing
│   ├── backtracking/               nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/           mergesort, quickselect, closestpair, strassen
│   ├── twopointers/                pairsum, removeduplicates, containerwithmostwater, threesum,
│   │                               validpalindrome
│   ├── slidingwindow/              maxsumsubarray, longestsubstringwithoutrepeats,
│   │                               minimumwindowsubstring
│   ├── stringmatching/             naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/            countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                       gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── unit/                       @Tag("unit"), one test class per lesson class
    │   ├── LessonMainsTest.java    every lesson folder has one main; each runs and prints
    │   ├── datastructures/<topic>/<Class>Test.java
    │   └── algorithms/<category>/<algorithm>/<Class>Test.java
    │       (+ sorting/SortingContract.java: shared sorting assertions, not a test)
    ├── integration/                @Tag("integration"), one class per scenario, named <Area><Scenario>Test
    └── regression/                 @Tag("regression")
        ├── support/Fixtures.java   shared fixture loader + op-script replayer
        ├── datastructures/         <Topic>FixturesTest per fixture key or file, <Topic>NamedBugsTest,
        │                           DsFixtureScripts (keyed scripts, constructor args, function cases)
        └── algorithms/             <Category>FixturesTest per fixture file, <Category>NamedBugsTest,
                                    CoreFixtureSupport / MoreFixtureSupport (shared helpers, not tests)
```
Every lesson folder has a `README.md` (what it is, how it works step by step, complexity, when to
use it, usage, common mistakes); every category folder has a `README.md` indexing its algorithms.

## Lessons
| Area | Lesson | Classes | Key idea |
|---|---|---|---|
| Data structures | [array](datastructures/array/README.md) | `DynamicArray` | doubling gives amortised O(1) push |
| | [linkedlist](datastructures/linkedlist/README.md) | `CircularLinkedList`, `DoublyLinkedList`, `SinglyLinkedList` | head + tail pointers, in-place reverse; doubly and circular variants |
| | [stack](datastructures/stack/README.md) | `ArrayStack` | LIFO on the end of an array |
| | [queue](datastructures/queue/README.md) | `CircularDeque`, `CircularQueue` | ring buffer, unroll on grow; deque adds both ends |
| | [binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree` | BST property, successor delete |
| | [hashtable](datastructures/hashtable/README.md) | `ChainingHashTable`, `LinearProbingHashTable` | separate chaining and linear probing, resize at a load factor |
| | [heap](datastructures/heap/README.md) | `BinaryHeap`, `MaxHeap`, `MinHeap`, `StablePriorityQueue` | sift up / sift down in an array; FIFO tie-break |
| | [binarytree](datastructures/binarytree/README.md) | `BinaryTree` | build from level order; recursive and iterative traversals |
| | [balancedtree](datastructures/balancedtree/README.md) | `AvlTree`, `RedBlackTree` | AVL rotations and CLRS red-black fix-ups |
| | [trie](datastructures/trie/README.md) | `Trie` | one node per prefix character |
| | [graph](datastructures/graph/README.md) | `AdjacencyListGraph`, `AdjacencyMatrixGraph` | adjacency list vs adjacency matrix behind one interface |
| | [disjointset](datastructures/disjointset/README.md) | `DisjointSet` | union by rank + path compression |
| | [rangequery](datastructures/rangequery/README.md) | `FenwickTree`, `SegmentTree` | segment tree and Fenwick tree |
| | [string](datastructures/string/README.md) | `StringFunctions`, `TextBuilder` | builder plus classic string exercises |
| | [matrix](datastructures/matrix/README.md) | `Matrix` | row-major grids: arithmetic, rotation, spiral, sorted search |
| [Sorting](algorithms/sorting/README.md) | [bubblesort](algorithms/sorting/bubblesort/README.md) | `BubbleSort` | swap neighbours, stop after a clean pass |
| | [selectionsort](algorithms/sorting/selectionsort/README.md) | `SelectionSort` | swap the suffix minimum to the front |
| | [insertionsort](algorithms/sorting/insertionsort/README.md) | `InsertionSort` | grow a sorted prefix |
| | [mergesort](algorithms/sorting/mergesort/README.md) | `MergeSort` | split, sort, merge; stable |
| | [quicksort](algorithms/sorting/quicksort/README.md) | `QuickSort` | median-of-three, 3-way partition, O(log n) stack |
| | [heapsort](algorithms/sorting/heapsort/README.md) | `HeapSort` | max-heap in place |
| | [countingsort](algorithms/sorting/countingsort/README.md) | `CountingSort` | count each value, write in order |
| | [radixsort](algorithms/sorting/radixsort/README.md) | `RadixSort` | stable LSD digit passes |
| | [bucketsort](algorithms/sorting/bucketsort/README.md) | `BucketSort` | equal-width buckets, sort each |
| | [shellsort](algorithms/sorting/shellsort/README.md) | `ShellSort` | gapped insertion sort |
| | [timsort](algorithms/sorting/timsort/README.md) | `TimSort` | natural runs + binary insertion + merges |
| [Searching](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md) | `LinearSearch` | works on unsorted data |
| | [binarysearch](algorithms/searching/binarysearch/README.md) | `BinarySearch` | leftmost match, lower bound, rotated arrays |
| | [jumpsearch](algorithms/searching/jumpsearch/README.md) | `JumpSearch` | jump in blocks of √n, scan one |
| | [interpolationsearch](algorithms/searching/interpolationsearch/README.md) | `InterpolationSearch` | probe where the value should be |
| | [exponentialsearch](algorithms/searching/exponentialsearch/README.md) | `ExponentialSearch` | double a bound, then binary search |
| | [ternarysearch](algorithms/searching/ternarysearch/README.md) | `TernarySearch` | peak of a unimodal array |
| | [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | `BinarySearchOnAnswer` | search where a monotonic predicate flips |
| [Graph traversal](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md) | `BreadthFirstSearch` | FIFO, level by level |
| | [dfs](algorithms/graphtraversal/dfs/README.md) | `DepthFirstSearch` | recursive pre-order |
| | [cycledetection](algorithms/graphtraversal/cycledetection/README.md) | `CycleDetection` | three-colour DFS (directed), parent edge (undirected) |
| | [connectedcomponents](algorithms/graphtraversal/connectedcomponents/README.md) | `ConnectedComponents` | traverse from every unseen vertex |
| | [bipartitecheck](algorithms/graphtraversal/bipartitecheck/README.md) | `BipartiteCheck` | BFS 2-colouring |
| [Shortest path](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md) | `Dijkstra` | binary heap, lazy deletion |
| | [bellmanford](algorithms/shortestpath/bellmanford/README.md) | `BellmanFord` | relax every edge n-1 times |
| | [floydwarshall](algorithms/shortestpath/floydwarshall/README.md) | `FloydWarshall` | all pairs, intermediate vertex k outermost |
| | [astar](algorithms/shortestpath/astar/README.md) | `AStar` | Dijkstra guided by a Manhattan heuristic on a grid |
| [Minimum spanning tree](algorithms/minimumspanningtree/README.md) | [kruskal](algorithms/minimumspanningtree/kruskal/README.md) | `Kruskal` | sort edges, join trees with union-find |
| | [prim](algorithms/minimumspanningtree/prim/README.md) | `Prim` | grow one tree with a heap |
| [Graph ordering](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | `TopologicalSortKahn` | peel off in-degree 0 vertices |
| | [topologicalsortdfs](algorithms/graphordering/topologicalsortdfs/README.md) | `TopologicalSortDfs` | reverse post-order |
| | [kosaraju](algorithms/graphordering/kosaraju/README.md) | `Kosaraju` | DFS order, then DFS on the transpose |
| | [tarjan](algorithms/graphordering/tarjan/README.md) | `Tarjan` | one DFS with low-links and a stack |
| [Dynamic programming](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md) | `Fibonacci` | memoisation vs tabulation |
| | [knapsack](algorithms/dynamicprogramming/knapsack/README.md) | `Knapsack` | capacity loop runs downwards |
| | [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md) | `LongestCommonSubsequence` | 2-D table over prefixes |
| | [longestincreasingsubsequence](algorithms/dynamicprogramming/longestincreasingsubsequence/README.md) | `LongestIncreasingSubsequence` | patience sorting |
| | [editdistance](algorithms/dynamicprogramming/editdistance/README.md) | `EditDistance` | Levenshtein table, rolling rows |
| | [coinchange](algorithms/dynamicprogramming/coinchange/README.md) | `CoinChange` | min over the last coin |
| | [matrixchainmultiplication](algorithms/dynamicprogramming/matrixchainmultiplication/README.md) | `MatrixChainMultiplication` | interval DP over split points |
| [Greedy](algorithms/greedy/README.md) | [activityselection](algorithms/greedy/activityselection/README.md) | `ActivitySelection` | earliest finish first |
| | [fractionalknapsack](algorithms/greedy/fractionalknapsack/README.md) | `FractionalKnapsack` | best value/weight ratio first |
| | [huffmancoding](algorithms/greedy/huffmancoding/README.md) | `HuffmanCoding` | merge the two rarest symbols |
| | [jobsequencing](algorithms/greedy/jobsequencing/README.md) | `JobSequencing` | latest free slot before the deadline |
| [Backtracking](algorithms/backtracking/README.md) | [nqueens](algorithms/backtracking/nqueens/README.md) | `NQueens` | place row by row, prune attacked columns and diagonals |
| | [sudokusolver](algorithms/backtracking/sudokusolver/README.md) | `SudokuSolver` | try digits cell by cell, undo on conflict |
| | [permutations](algorithms/backtracking/permutations/README.md) | `Permutations` | choose an unused element, recurse, undo |
| | [subsets](algorithms/backtracking/subsets/README.md) | `Subsets` | include or skip each element |
| | [ratinamaze](algorithms/backtracking/ratinamaze/README.md) | `RatInAMaze` | DFS over grid moves, unmark on return |
| [Divide and conquer](algorithms/divideandconquer/README.md) | [mergesort](algorithms/divideandconquer/mergesort/README.md) | `MergeSortInversions` | count split inversions while merging |
| | [quickselect](algorithms/divideandconquer/quickselect/README.md) | `QuickSelect` | partition, recurse into one side |
| | [closestpair](algorithms/divideandconquer/closestpair/README.md) | `ClosestPair` | split by x, check the middle strip |
| | [strassen](algorithms/divideandconquer/strassen/README.md) | `Strassen` | 7 recursive products instead of 8 |
| [Two pointers](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md) | `PairSum` | discard from both ends |
| | [removeduplicates](algorithms/twopointers/removeduplicates/README.md) | `RemoveDuplicates` | slow write, fast read |
| | [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | `ContainerWithMostWater` | move the shorter line |
| | [threesum](algorithms/twopointers/threesum/README.md) | `ThreeSum` | sort, fix one, two-pointer the rest |
| | [validpalindrome](algorithms/twopointers/validpalindrome/README.md) | `ValidPalindrome` | inward, skip non-alphanumerics |
| [Sliding window](algorithms/slidingwindow/README.md) | [maxsumsubarray](algorithms/slidingwindow/maxsumsubarray/README.md) | `MaxSumSubarray` | add the new element, drop the old |
| | [longestsubstringwithoutrepeats](algorithms/slidingwindow/longestsubstringwithoutrepeats/README.md) | `LongestSubstringWithoutRepeats` | jump the left edge past the repeat |
| | [minimumwindowsubstring](algorithms/slidingwindow/minimumwindowsubstring/README.md) | `MinimumWindowSubstring` | grow until valid, shrink while valid |
| [String matching](algorithms/stringmatching/README.md) | [naive](algorithms/stringmatching/naive/README.md) | `NaiveSearch` | try every start |
| | [kmp](algorithms/stringmatching/kmp/README.md) | `KnuthMorrisPratt` | prefix function, never re-read the text |
| | [rabinkarp](algorithms/stringmatching/rabinkarp/README.md) | `RabinKarp` | rolling hash, verify hits |
| | [zalgorithm](algorithms/stringmatching/zalgorithm/README.md) | `ZAlgorithm` | Z-array of pattern + text |
| | [manacher](algorithms/stringmatching/manacher/README.md) | `Manacher` | mirrored palindrome radii |
| [Bit manipulation](algorithms/bitmanipulation/README.md) | [countsetbits](algorithms/bitmanipulation/countsetbits/README.md) | `CountSetBits` | n &= n - 1 clears the lowest set bit |
| | [poweroftwo](algorithms/bitmanipulation/poweroftwo/README.md) | `PowerOfTwo` | n > 0 && n & (n - 1) == 0 |
| | [singlenumber](algorithms/bitmanipulation/singlenumber/README.md) | `SingleNumber` | XOR cancels the pairs |
| | [bitmasksubsets](algorithms/bitmanipulation/bitmasksubsets/README.md) | `BitmaskSubsets` | mask i selects element j when bit j is set |
| [Math](algorithms/math/README.md) | [gcdlcm](algorithms/math/gcdlcm/README.md) | `GcdLcm` | Euclid; divide before multiplying |
| | [sieve](algorithms/math/sieve/README.md) | `Sieve` | cross out multiples from p² |
| | [fastpower](algorithms/math/fastpower/README.md) | `FastPower` | square and multiply |
| | [modularinverse](algorithms/math/modularinverse/README.md) | `ModularInverse` | extended Euclid |

Support code for the graph lessons: [graphutil](algorithms/graphutil/README.md).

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
  `LessonMainsTest` scans the source tree, checks that every lesson folder has exactly one
  `main`, and runs each one with `System.out` captured.
- **Integration** (`tests/integration/`, one scenario per class): every sort agrees and its output
  works with every sorted search; BST in-order vs merge sort vs `removeDuplicates`, and AVL /
  red-black in-order vs the BST; BFS/DFS/Dijkstra reachability (BFS on the tutorial queue);
  Dijkstra vs Bellman-Ford vs Floyd-Warshall; Kruskal vs Prim; Kahn vs DFS topological order and
  Kosaraju vs Tarjan; disjoint set vs graph components; hash tables vs `HashMap`; heap drain vs
  heap sort; segment/Fenwick tree vs brute force; trie autocomplete vs a sorted filter; quickselect
  vs sorting; Strassen vs naive multiplication; the four string searches agree; backtracking
  subsets vs bitmask subsets; queue reversed with the stack; linked list → dynamic array → merge
  sort; the DP lessons checked against brute force on seeded random inputs.
- **Regression**: every case in the shared files under `../fixtures/regression/datastructures/`
  and `../fixtures/regression/algorithms/` (at least one `*FixturesTest` per file; the graph
  lessons replay `graphtraversal.json`, `shortestpath.json`, `minimumspanningtree.json` and
  `graphordering.json`), plus `*NamedBugsTest` classes such as
  `quickSortOnLargeSortedInputDoesNotOverflowStack`, `queueWrapThenGrowKeepsFifoOrder` and
  `bstRemoveRootWithTwoChildrenUsesInorderSuccessor`.

## Running the lessons
Every lesson folder has one class with a `public static void main` that demonstrates the lesson
on a small input (main operations, an edge case and a caught error) and prints one line per step.
It lives in the lesson's primary class, the one its README is about; for topics with variants
(`AvlTree` and `RedBlackTree`, the three linked lists, ...) the one `main` covers them all. Each
lesson README has a "How to run" section with its exact command.
```bash
cd dsa/java
make run CLASS=datastructures.array.DynamicArray        # one lesson (compiles first)
make run CLASS=algorithms.sorting.mergesort.MergeSort
mvn -q compile && java -cp target/classes datastructures.array.DynamicArray   # without make
make run-all                                            # every lesson main, stops at the first failure
```
The demos are deterministic, need no network and finish in well under a second each.

## Adding a lesson
Adding a lesson only **adds** files. Nothing central has to change: Maven compiles every `.java`
file under this folder (except `tests/` and `target/`), and Surefire runs every class whose name
ends in `Test` under `tests/`, selected by its tag.

| What | Where (example: `algorithms/searching/jumpsearch`) |
|---|---|
| Code | `algorithms/<category>/<algorithm>/<Class>.java`, package `algorithms.<category>.<algorithm>` (e.g. `algorithms.searching.jumpsearch.JumpSearch`). Data structures: `datastructures/<topic>/<Class>.java`, package `datastructures.<topic>`; a variant (doubly linked list, deque) is another file in the same topic folder. Algorithms are `public final` classes with a private constructor and static methods named like the fixture keys in camelCase (`jump_search` → `jumpSearch`). |
| Lesson README | `README.md` next to the code: what it is, how it works step by step, complexity, when to use it, usage snippet, common mistakes, and a "How to run" section (before "Related lessons") with the `make run CLASS=...` command. |
| Demo `main` | give the lesson's primary class a `public static void main(String[] args)` with Javadoc that demonstrates the lesson (main operations, one edge case, one caught error; variants in the same folder too) and prints one line per step. Exactly one per lesson folder: `LessonMainsTest` fails otherwise, and `make run-all` picks it up without any other change. |
| Category index | add a row (link, summary, complexity) to `algorithms/<category>/README.md`, or for a data-structure variant mention it in the topic README. |
| Unit test | `tests/unit/algorithms/<category>/<algorithm>/<Class>Test.java`, package `unit.algorithms.<category>.<algorithm>`, `@Tag("unit")`. Data structures: `tests/unit/datastructures/<topic>/<Class>Test.java`. New sorts call `unit.algorithms.sorting.SortingContract` (`assertHandlesEdgeCases`, `assertMatchesCollectionsSortOnRandomInput`, `assertDoesNotMutateInput`, `assertStable`, `assertSortsStrings`) with a method reference. |
| Integration test | `tests/integration/<Area><Scenario>Test.java`, package `integration`, `@Tag("integration")`, where `<Area>` is `Algorithms` or `Datastructures` (e.g. `AlgorithmsMinimumSpanningTreeUnionFindTest`). One scenario per file. |
| Regression: fixtures | `tests/regression/<area>/<Name>FixturesTest.java`, package `regression.<area>`, `@Tag("regression")`. Use `regression.support.Fixtures`: `load("algorithms/<category>.json")` (path relative to `dsa/fixtures/regression`), `each(array)`, `ints`, `intArray`, `intMatrix` (edge lists), `assertJsonEquals`, `scriptTests("datastructures/<topic>.json", () -> opsMap)` for operation scripts, `runScript(case, opsMap)`, and `sortingTests("bubbleSort", BubbleSort::bubbleSort)` to run every `sorting.json` case against a new sort. Package-private helpers next to the tests: `regression.datastructures.DsFixtureScripts` (`scripts(file, key, ...)` for keys other than `cases`, constructor `args`, `outcome` for function cases), `regression.algorithms.CoreFixtureSupport` (`expectResultOrError` for sorting, searching and graph files) and `regression.algorithms.MoreFixtureSupport` (`expect`, `strings`, `name` for the other categories). |
| Regression: named bugs | `tests/regression/<area>/<Lesson>NamedBugsTest.java`, one method per bug, Javadoc says what the broken version did. |

Class names must be unique within a package (several lessons add classes to `integration` and
`regression.<area>`), so name test classes after the lesson. Helper classes in `tests/` must
**not** end in `Test`.

Files a lesson must **not** need to edit: `pom.xml`, `Makefile`, this `README.md`,
`tests/regression/support/Fixtures.java`, `tests/unit/algorithms/sorting/SortingContract.java`,
the shared helpers (`DsFixtureScripts`, `CoreFixtureSupport`, `MoreFixtureSupport`),
`algorithms/graphutil/`, the existing `*FixturesTest` / `*NamedBugsTest` classes (add a new class,
e.g. `TwoPointersMoreFixturesTest`, rather than editing one), and any other lesson's code, README
or tests. Graph lessons take plain inputs `(int n, int[][] edges, boolean directed, int source)`
and use `algorithms.graphutil`: `GraphUtil.adjacencyLists(n, edges, directed)` and
`GraphUtil.checkVertex(n, v)`, `GraphInput.validate` for a raw edge list (Bellman-Ford, Kruskal,
Floyd-Warshall), `GraphGroups.normalise` to put components in canonical order, and `UnionFind` (Kruskal).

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
