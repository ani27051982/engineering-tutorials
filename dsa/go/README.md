# Data structures and algorithms in Go

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/go--dsa-go.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/go.yml)

Small Go packages with doc comments, a runnable example, a runnable demo
(`demo/main.go`), unit tests and a README each. The same lessons exist in
Java, Python, Node.js, Rust and R under `dsa/<language>/` with identical
folder names, and all of them are checked against the shared fixtures in
`dsa/fixtures/regression/`.

Data structures live in `datastructures/<topic>/`. Every algorithm lives in
its own folder, `algorithms/<category>/<algorithm>/`, and every folder is
its own Go package: 15 data-structure topics (variants are extra files in
the topic's package) and 74 algorithms in 15 categories.

## Layout

```
dsa/go/
├── go.mod                          module tutorials/dsa (go 1.22, no dependencies)
├── Makefile                        test-unit, test-integration, test-regression, test (+ vet, fmt, run-all)
├── README.md
├── datastructures/
│   ├── array/                      DynamicArray
│   ├── linkedlist/                 CircularLinkedList, DoublyLinkedList, LinkedList
│   ├── stack/                      Stack
│   ├── queue/                      Deque, Queue
│   ├── binarysearchtree/           Tree (unbalanced BST of ints)
│   ├── hashtable/                  ChainingHashTable, LinearProbingHashTable
│   ├── heap/                       MinHeap, MaxHeap, PriorityQueue
│   ├── binarytree/                 Tree, FromLevelOrder
│   ├── balancedtree/               AVLTree, RedBlackTree
│   ├── trie/                       Trie
│   ├── graph/                      AdjacencyList, AdjacencyMatrix
│   ├── disjointset/                DisjointSet
│   ├── rangequery/                 FenwickTree, SegmentTree
│   ├── string/                     Builder; ReverseWords, IsAnagram, RLEEncode/RLEDecode, LongestCommonPrefix
│   └── matrix/                     [][]int functions: Add, Multiply, Transpose, RotateClockwise, SpiralOrder, ...
├── algorithms/
│   ├── graphutil/                  support code: (n, edges, directed) -> adjacency lists (not a lesson)
│   │   └── groups/                 Normalise: canonical order for components (not a lesson)
│   ├── sorting/
│   │   ├── internal/sortcheck/     shared sorting-contract checks for unit tests (not a lesson)
│   │   └── bubblesort/  selectionsort/  insertionsort/  mergesort/
│   │       quicksort/  heapsort/  countingsort/  radixsort/
│   │       bucketsort/  shellsort/  timsort/
│   ├── searching/                  linearsearch/  binarysearch/  jumpsearch/  interpolationsearch/
│   │                               exponentialsearch/  ternarysearch/  binarysearchonanswer/
│   ├── graphtraversal/             bfs/  dfs/  cycledetection/  connectedcomponents/
│   │                               bipartitecheck/
│   ├── shortestpath/               dijkstra/  bellmanford/  floydwarshall/  astar/
│   ├── minimumspanningtree/        kruskal/  prim/
│   ├── graphordering/              topologicalsortkahn/  topologicalsortdfs/  kosaraju/  tarjan/
│   ├── dynamicprogramming/         fibonacci/  knapsack/  longestcommonsubsequence/
│   │                               longestincreasingsubsequence/  editdistance/  coinchange/
│   │                               matrixchainmultiplication/
│   ├── greedy/                     activityselection/  fractionalknapsack/  huffmancoding/
│   │                               jobsequencing/
│   ├── backtracking/               nqueens/  sudokusolver/  permutations/  subsets/  ratinamaze/
│   ├── divideandconquer/           mergesort/  quickselect/  closestpair/  strassen/
│   ├── twopointers/                pairsum/  removeduplicates/  containerwithmostwater/  threesum/
│   │                               validpalindrome/
│   ├── slidingwindow/              maxsumsubarray/  longestsubstringwithoutrepeats/
│   │                               minimumwindowsubstring/
│   ├── stringmatching/             naive/  kmp/  rabinkarp/  zalgorithm/  manacher/
│   ├── bitmanipulation/            countsetbits/  poweroftwo/  singlenumber/  bitmasksubsets/
│   └── math/                       gcdlcm/  sieve/  fastpower/  modularinverse/
└── tests/
    ├── integration/                one scenario per file   (build tag: integration)
    └── regression/                 one file per fixture file or key + named bug tests (build tag: regression)
```

Every category folder has a `README.md` that indexes its algorithms with a
one-line summary and their complexity.

Each lesson folder holds:

| File | Purpose |
|---|---|
| `<name>.go` | the implementation, with a doc comment on every exported name |
| `<name>_test.go` | unit tests (package-internal, so they can check invariants) |
| `example_test.go` | a runnable `Example` that `go test` checks and `go doc` shows |
| `demo/main.go` | a runnable demo (`package main`) that prints each step of the lesson: `go run ./<path>/demo` |
| `README.md` | what it is, how it works step by step, complexity, when to use it, usage, common mistakes |

## Prerequisites

* Go 1.22 or newer (`go version`). Nothing else: the module has no
  dependencies, so no network access is needed.
* `make` (optional; every target is a single `go` command you can run by
  hand).

## Running the lessons

Every lesson folder has a demo you can run directly. Go cannot put a runnable
`main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson that imports it and prints each step, the
edge cases and, where the API can fail, the error it returns. From `dsa/go/`:

```sh
go run ./datastructures/array/demo            # one lesson
go run ./algorithms/shortestpath/dijkstra/demo
make run-all                                  # every demo, stops at the first failure
```

The demos are deterministic, need no network and finish in well under a
second each. `go list ./... | grep '/demo$'` lists them all.

## Running the tests

From `dsa/go/`:

```sh
make test-unit          # go test -count=1 ./datastructures/... ./algorithms/...
make test-integration   # go test -count=1 -tags integration ./tests/integration/...
make test-regression    # go test -count=1 -tags regression ./tests/regression/...
make test               # all three
make vet                # go vet, with and without the build tags
make fmt                # fails if any file is not gofmt-formatted
```

Useful variations:

```sh
go test -v -run TestReverse ./datastructures/linkedlist         # one test, verbose
go test ./algorithms/sorting/...                                # one category
go test -run Example ./...                                      # only the examples
go test -cover ./datastructures/... ./algorithms/...            # coverage per package
go doc tutorials/dsa/algorithms/shortestpath/dijkstra Dijkstra  # read the docs
```

## Go-specific notes

* **Why unit tests sit next to the code.** Go compiles `x_test.go` files
  together with the package in the same folder, so a test can see unexported
  fields (the queue's `head`, the BST's `root`) and check invariants directly.
  That is the Go idiom, so `tests/` only holds the cross-package suites.
  `example_test.go` files use the external `<pkg>_test` package instead, so
  they read exactly like client code.
* **One package per algorithm.** `algorithms/sorting/mergesort` is package
  `mergesort` with `MergeSort`; `algorithms/searching/binarysearch` is
  package `binarysearch` with `BinarySearch`, `LowerBound` and
  `SearchRotated`. Category folders hold only a README, and `go test
  ./algorithms/...` finds every package by itself, so no central file lists
  the lessons.
* **Graph algorithms take plain inputs.** `bfs.BFS(n, edges, directed,
  source)`, `dfs.DFS(...)`, `dijkstra.Dijkstra(...)` and
  `topologicalsortkahn.TopologicalSort(n, edges)` take `edges` as `[][]int`
  of `[u, v]` (weight 1) or `[u, v, w]`, exactly like the fixtures.
  `algorithms/graphutil.BuildAdjacency` turns them into adjacency lists that
  keep edge order; an undirected edge is appended to both endpoints' lists
  at insertion time. BFS and Kahn's algorithm run on the tutorial queue from
  `datastructures/queue`.
* **Why build tags for integration and regression.** Every file in
  `tests/integration` and `tests/regression` starts with
  `//go:build integration` or `//go:build regression`, so a plain
  `go test ./...` stays fast. A `doc.go` without a tag keeps each folder a
  valid package, which is why `go test ./...` and `go vet ./...` print
  `[no test files]` for them instead of failing.
* **Errors are values.** Operations that can fail return `(T, error)` or
  `error`, never panic. Packages export sentinel errors (`stack.ErrEmpty`,
  `array.ErrIndexOutOfRange`, `graphutil.ErrVertexOutOfRange`,
  `dijkstra.ErrNegativeWeight`, ...). Some are wrapped with details via
  `fmt.Errorf("%w: ...")`, so compare with `errors.Is`, never with `==`.
* **Generics.** The containers are generic (`stack.New[string]()`), the
  comparison-based sorts and searches use `cmp.Ordered`. The BST is
  `int`-only, as the shared spec asks, to keep the lesson about the tree.
* **Fixture names vs Go names.** Fixture operations are snake_case and map to
  Go's exported CamelCase: `push_back` → `PushBack`, `index_of` → `IndexOf`,
  `to_list` → `ToSlice` (a slice is Go's list). The mapping lives in each
  `tests/regression/datastructures_<topic>_fixture_test.go`.
* **Nil vs empty slices.** Every function that returns a slice returns a
  non-nil one, so JSON encodes it as `[]` like the fixtures, not `null`.
* **Fixture paths.** The regression helper walks up from the test's working
  directory to `go.mod` and reads `../fixtures/regression/<relPath>`, where
  `relPath` is like `"algorithms/sorting.json"`.
* **`-count=1`.** The Makefile disables Go's test cache because Go does not
  notice when a fixture file outside the module changes.

## Topics
| Topic | Package | Main API | Lesson |
|---|---|---|---|
| Dynamic array | `datastructures/array` | `DynamicArray` | [README](datastructures/array/README.md) |
| Linked lists | `datastructures/linkedlist` | `CircularLinkedList`, `DoublyLinkedList`, `LinkedList` | [README](datastructures/linkedlist/README.md) |
| Stack | `datastructures/stack` | `Stack` | [README](datastructures/stack/README.md) |
| Queue and deque | `datastructures/queue` | `Deque`, `Queue` | [README](datastructures/queue/README.md) |
| Binary search tree | `datastructures/binarysearchtree` | `Tree` | [README](datastructures/binarysearchtree/README.md) |
| Hash tables | `datastructures/hashtable` | `ChainingHashTable`, `LinearProbingHashTable` | [README](datastructures/hashtable/README.md) |
| Heaps and priority queue | `datastructures/heap` | `MinHeap`, `MaxHeap`, `PriorityQueue` | [README](datastructures/heap/README.md) |
| Binary tree | `datastructures/binarytree` | `FromLevelOrder`, `Tree` | [README](datastructures/binarytree/README.md) |
| Balanced trees | `datastructures/balancedtree` | `AVLTree`, `RedBlackTree` | [README](datastructures/balancedtree/README.md) |
| Trie | `datastructures/trie` | `Trie` | [README](datastructures/trie/README.md) |
| Graph | `datastructures/graph` | `AdjacencyList`, `AdjacencyMatrix` | [README](datastructures/graph/README.md) |
| Disjoint set (union-find) | `datastructures/disjointset` | `DisjointSet` | [README](datastructures/disjointset/README.md) |
| Range queries | `datastructures/rangequery` | `FenwickTree`, `SegmentTree` | [README](datastructures/rangequery/README.md) |
| Strings | `datastructures/string` | `Builder`, `ReverseWords`, `IsAnagram`, `RLEEncode`, `RLEDecode`, `LongestCommonPrefix` | [README](datastructures/string/README.md) |
| Matrix | `datastructures/matrix` | `Add`, `Multiply`, `Transpose`, `RotateClockwise`, `SpiralOrder`, `SearchSorted` | [README](datastructures/matrix/README.md) |
| Sorting | `algorithms/sorting/*` | `BubbleSort`, `SelectionSort`, `InsertionSort`, `MergeSort`, `QuickSort`, `HeapSort`, `CountingSort`, `RadixSort`, `BucketSort`, `ShellSort`, `TimSort` | [index](algorithms/sorting/README.md): [bubblesort](algorithms/sorting/bubblesort/README.md), [selectionsort](algorithms/sorting/selectionsort/README.md), [insertionsort](algorithms/sorting/insertionsort/README.md), [mergesort](algorithms/sorting/mergesort/README.md), [quicksort](algorithms/sorting/quicksort/README.md), [heapsort](algorithms/sorting/heapsort/README.md), [countingsort](algorithms/sorting/countingsort/README.md), [radixsort](algorithms/sorting/radixsort/README.md), [bucketsort](algorithms/sorting/bucketsort/README.md), [shellsort](algorithms/sorting/shellsort/README.md), [timsort](algorithms/sorting/timsort/README.md) |
| Searching | `algorithms/searching/*` | `LinearSearch`, `LowerBound`, `BinarySearch`, `SearchRotated`, `JumpSearch`, `InterpolationSearch`, `ExponentialSearch`, `TernarySearch`, `IntSqrt`, `MinEatingSpeed`, `ShipWithinDays` | [index](algorithms/searching/README.md): [linearsearch](algorithms/searching/linearsearch/README.md), [binarysearch](algorithms/searching/binarysearch/README.md), [jumpsearch](algorithms/searching/jumpsearch/README.md), [interpolationsearch](algorithms/searching/interpolationsearch/README.md), [exponentialsearch](algorithms/searching/exponentialsearch/README.md), [ternarysearch](algorithms/searching/ternarysearch/README.md), [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) |
| Graph traversal | `algorithms/graphtraversal/*` | `BFS`, `DFS`, `HasCycle`, `ConnectedComponents`, `IsBipartite`, `BipartiteColoring` | [index](algorithms/graphtraversal/README.md): [bfs](algorithms/graphtraversal/bfs/README.md), [dfs](algorithms/graphtraversal/dfs/README.md), [cycledetection](algorithms/graphtraversal/cycledetection/README.md), [connectedcomponents](algorithms/graphtraversal/connectedcomponents/README.md), [bipartitecheck](algorithms/graphtraversal/bipartitecheck/README.md) |
| Shortest path | `algorithms/shortestpath/*` | `Dijkstra`, `BellmanFord`, `FloydWarshall`, `AStarGrid` | [index](algorithms/shortestpath/README.md): [dijkstra](algorithms/shortestpath/dijkstra/README.md), [bellmanford](algorithms/shortestpath/bellmanford/README.md), [floydwarshall](algorithms/shortestpath/floydwarshall/README.md), [astar](algorithms/shortestpath/astar/README.md) |
| Minimum spanning tree | `algorithms/minimumspanningtree/*` | `Kruskal`, `Prim` | [index](algorithms/minimumspanningtree/README.md): [kruskal](algorithms/minimumspanningtree/kruskal/README.md), [prim](algorithms/minimumspanningtree/prim/README.md) |
| Graph ordering | `algorithms/graphordering/*` | `topologicalsortkahn.TopologicalSort`, `topologicalsortdfs.TopologicalSort`, `Kosaraju`, `Tarjan` | [index](algorithms/graphordering/README.md): [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md), [topologicalsortdfs](algorithms/graphordering/topologicalsortdfs/README.md), [kosaraju](algorithms/graphordering/kosaraju/README.md), [tarjan](algorithms/graphordering/tarjan/README.md) |
| Dynamic programming | `algorithms/dynamicprogramming/*` | `FibonacciMemo`, `FibonacciBottomUp`, `Knapsack`, `LCS`, `LISLength`, `LISSequence`, `EditDistance`, `CoinChange`, `MatrixChain` | [index](algorithms/dynamicprogramming/README.md): [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md), [knapsack](algorithms/dynamicprogramming/knapsack/README.md), [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md), [longestincreasingsubsequence](algorithms/dynamicprogramming/longestincreasingsubsequence/README.md), [editdistance](algorithms/dynamicprogramming/editdistance/README.md), [coinchange](algorithms/dynamicprogramming/coinchange/README.md), [matrixchainmultiplication](algorithms/dynamicprogramming/matrixchainmultiplication/README.md) |
| Greedy | `algorithms/greedy/*` | `ActivitySelection`, `FractionalKnapsack`, `HuffmanCodes`, `HuffmanTotalBits`, `JobSequencing` | [index](algorithms/greedy/README.md): [activityselection](algorithms/greedy/activityselection/README.md), [fractionalknapsack](algorithms/greedy/fractionalknapsack/README.md), [huffmancoding](algorithms/greedy/huffmancoding/README.md), [jobsequencing](algorithms/greedy/jobsequencing/README.md) |
| Backtracking | `algorithms/backtracking/*` | `NQueensSolutions`, `NQueensCount`, `SudokuSolve`, `Permutations`, `Subsets`, `RatInMaze` | [index](algorithms/backtracking/README.md): [nqueens](algorithms/backtracking/nqueens/README.md), [sudokusolver](algorithms/backtracking/sudokusolver/README.md), [permutations](algorithms/backtracking/permutations/README.md), [subsets](algorithms/backtracking/subsets/README.md), [ratinamaze](algorithms/backtracking/ratinamaze/README.md) |
| Divide and conquer | `algorithms/divideandconquer/*` | `MergeSortCountInversions`, `Quickselect`, `ClosestPair`, `Strassen` | [index](algorithms/divideandconquer/README.md): [mergesort](algorithms/divideandconquer/mergesort/README.md), [quickselect](algorithms/divideandconquer/quickselect/README.md), [closestpair](algorithms/divideandconquer/closestpair/README.md), [strassen](algorithms/divideandconquer/strassen/README.md) |
| Two pointers | `algorithms/twopointers/*` | `PairSum`, `RemoveDuplicates`, `MaxArea`, `ThreeSum`, `IsPalindrome` | [index](algorithms/twopointers/README.md): [pairsum](algorithms/twopointers/pairsum/README.md), [removeduplicates](algorithms/twopointers/removeduplicates/README.md), [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md), [threesum](algorithms/twopointers/threesum/README.md), [validpalindrome](algorithms/twopointers/validpalindrome/README.md) |
| Sliding window | `algorithms/slidingwindow/*` | `MaxSumSubarray`, `LongestSubstringWithoutRepeats`, `MinimumWindowSubstring` | [index](algorithms/slidingwindow/README.md): [maxsumsubarray](algorithms/slidingwindow/maxsumsubarray/README.md), [longestsubstringwithoutrepeats](algorithms/slidingwindow/longestsubstringwithoutrepeats/README.md), [minimumwindowsubstring](algorithms/slidingwindow/minimumwindowsubstring/README.md) |
| String matching | `algorithms/stringmatching/*` | `NaiveSearch`, `PrefixFunction`, `KMPSearch`, `RabinKarpHash`, `RabinKarpSearch`, `RabinKarpCandidates`, `ZArray`, `ZSearch`, `Manacher` | [index](algorithms/stringmatching/README.md): [naive](algorithms/stringmatching/naive/README.md), [kmp](algorithms/stringmatching/kmp/README.md), [rabinkarp](algorithms/stringmatching/rabinkarp/README.md), [zalgorithm](algorithms/stringmatching/zalgorithm/README.md), [manacher](algorithms/stringmatching/manacher/README.md) |
| Bit manipulation | `algorithms/bitmanipulation/*` | `CountSetBits`, `IsPowerOfTwo`, `SingleNumber`, `BitmaskSubsets` | [index](algorithms/bitmanipulation/README.md): [countsetbits](algorithms/bitmanipulation/countsetbits/README.md), [poweroftwo](algorithms/bitmanipulation/poweroftwo/README.md), [singlenumber](algorithms/bitmanipulation/singlenumber/README.md), [bitmasksubsets](algorithms/bitmanipulation/bitmasksubsets/README.md) |
| Math | `algorithms/math/*` | `GCD`, `LCM`, `Sieve`, `FastPower`, `ModInverse` | [index](algorithms/math/README.md): [gcdlcm](algorithms/math/gcdlcm/README.md), [sieve](algorithms/math/sieve/README.md), [fastpower](algorithms/math/fastpower/README.md), [modularinverse](algorithms/math/modularinverse/README.md) |
| Graph support | `algorithms/graphutil`, `algorithms/graphutil/groups` | `BuildAdjacency`, `CheckVertex`, `groups.Normalise` | [README](algorithms/graphutil/README.md) |

## What the test suites cover

* **Unit** (next to the code): each lesson alone, including error paths
  (`errors.Is` on every sentinel), white-box invariant checks and one
  runnable example per package. Every sort also passes the shared contract
  in `algorithms/sorting/internal/sortcheck`.
* **Integration** (`tests/integration`, one scenario per file, named
  `algorithms_...` or `datastructures_...`):
  1. sorting and searching: all sorts agree; every sort's output works with
     `BinarySearch` and `LowerBound`; jump, interpolation and exponential
     search agree with binary search; quickselect agrees with sorting;
  2. trees: BST in-order equals `MergeSort` of the distinct values and
     `RemoveDuplicates(MergeSort(xs))`; AVL and red-black trees match the BST;
  3. graphs: BFS (on the tutorial queue), DFS and Dijkstra agree on
     reachability; Dijkstra, Bellman-Ford and Floyd-Warshall agree; Kruskal
     and Prim find the same weight; both topological sorts are valid;
     Kosaraju and Tarjan agree; disjoint set matches BFS components;
  4. containers: reversing a queue with the stack; linked list → dynamic
     array → merge sort; hash tables vs `map`; heap drain vs heap sort;
     range queries vs brute force; trie autocomplete vs a sorted filter;
  5. coin change, knapsack, LIS, edit distance and matrix chain against
     brute force on seeded random inputs; both Fibonacci variants agree;
     Strassen vs naive multiplication; the four string searches agree;
     backtracking subsets vs bitmask subsets.
* **Regression** (`tests/regression`): every case of every shared fixture
  file under `dsa/fixtures/regression/{datastructures,algorithms}/`, at least
  one test file per fixture file (one subtest per case; the graph lessons
  replay `graphtraversal.json`, `shortestpath.json`,
  `minimumspanningtree.json` and `graphordering.json`), plus named bug tests
  in `*_bugs_test.go` files, such as
  `TestQuickSortOnTenThousandSortedElementsDoesNotDegrade`,
  `TestQueueWrapThenGrowKeepsOrder` and
  `TestBSTRemoveRootWithTwoChildrenUsesSuccessor`.

## Adding a lesson

New lessons only **add** files. You should never need to edit `go.mod`, the
`Makefile`, any `doc.go`, `tests/regression/helpers_test.go`,
`tests/integration/helpers_test.go`, the shared regression helpers
(`algorithms_core_helpers_test.go`, `algorithms_more_helpers_test.go`,
`datastructures_ds_helpers_test.go`), `algorithms/graphutil/` (including
`graphutil/groups`), `algorithms/sorting/internal/sortcheck/`, or another
lesson's files. Go
discovers packages by folder, so there is no central list to update.

1. **Code.** Create `algorithms/<category>/<algorithm>/` (or
   `datastructures/<topic>/`, or a new file in an existing topic folder for a
   variant such as `linkedlist/doubly_linked_list.go`). The package name is
   the folder name. Doc comment on every exported name, Big-O in the doc
   comments, sentinel errors with `errors.Is`, non-nil slices. Graph
   algorithms take `(n int, edges [][]int, directed bool, source int)` where
   relevant and call `graphutil.BuildAdjacency` / `graphutil.CheckVertex`;
   lessons that return vertex groups (components) pass them through
   `groups.Normalise` so every language compares the same canonical form.
2. **README.md** in the lesson folder: what it is, how it works step by
   step, complexity, when to use it, API, usage snippet, common mistakes.
   Then add a row with a link, summary and complexity to the category
   `README.md` (or mention a variant in the topic README), and add the
   lesson to the tree and the topic table of this README.
3. **Demo**: give it a runnable `demo/main.go` (`package main`, a Go doc
   comment saying what it shows and how to run it) that imports the lesson
   package and prints its main operations, an edge case and, if the API can
   fail, an error. Add a `## How to run` section with the `go run ./<path>/demo`
   command to the lesson README, right after its first paragraph.
   `make run-all` picks the demo up by itself.
4. **Unit tests** next to the code: `<name>_test.go` (package-internal) and
   `example_test.go` (package `<name>_test`, with an `// Output:` block).
   A new sort calls `sortcheck.Contract(t, YourSort[int])` and, if generic,
   `sortcheck.Strings(t, YourSort[string])`.
5. **Integration tests**: one new file per scenario in `tests/integration/`,
   named `algorithms_<what>_test.go` or `datastructures_<what>_test.go`,
   starting with `//go:build integration` and `package integration`.
   `randomInts(seed, n, span)` from `helpers_test.go` gives reproducible
   input. All files share one package, so make every top-level name unique
   (prefix helpers with your lesson's name).
6. **Regression tests**: in `tests/regression/`, starting with
   `//go:build regression` and `package regression`:
   * one file per fixture file:
     `algorithms_<category>_fixture_test.go` or
     `datastructures_<topic>_fixture_test.go`. If your fixture file already
     has a test file (a new key in an existing category), add
     `algorithms_<category>_<algorithm>_fixture_test.go` that decodes only
     your key, rather than editing the existing file;
   * decode with `loadFixture(t, "algorithms/<category>.json", &v)` (path
     relative to `dsa/fixtures/regression`);
   * replay operation scripts with
     `runScripts(t, "datastructures/<topic>.json", func() dispatcher {...})`;
     the dispatcher maps snake_case op names to methods, returns
     `(nil, nil)` for mutators, a non-nil error for "error", and
     `unknown(op)` for an op it does not know;
   * a new sort runs the shared sorting cases with
     `runSortingFixture(t, map[string]func([]int) []int{"BubbleSort": bubblesort.BubbleSort[int]})`
     in its own `algorithms_sorting_<algorithm>_fixture_test.go`;
   * compare JSON-shaped results with `assertJSONEqual(t, label, got, want)`
     and guard "became quadratic" bugs with `withDeadline(t, limit, f)`;
   * fixture keys other than `cases`, constructor `args` and function-style
     cases: `DSLoadKey` and `DSRunKeyedScripts` (with `DSArgs`) in
     `datastructures_ds_helpers_test.go`; "error"-or-value checks:
     `coreCheckOutcome` (sorting, searching, graph files) and `moreCheck`
     (the other algorithm categories);
   * named bug tests go in `algorithms_<category>_bugs_test.go` (or
     `algorithms_<category>_<algorithm>_bugs_test.go`) or
     `datastructures_<topic>_bugs_test.go`, each named after the bug.

   Test names share one package: use `TestFixture<Area><Topic>` and
   `Test<WhatTheBugWas>`.
7. Run `make test`, `make vet`, `make fmt` and `make run-all`.
