# Data structures and algorithms in Go

Small Go packages with doc comments, a runnable example, unit tests and a
README each. The same lessons exist in Java, Python, Node.js, Rust and R
under `dsa/<language>/` with identical folder names, and all of them are
checked against the shared fixtures in `dsa/fixtures/regression/`.

Data structures live in `datastructures/<topic>/`. Every algorithm lives in
its own folder, `algorithms/<category>/<algorithm>/`, and every folder is
its own Go package. Folders marked "coming" are part of the target
catalogue but not built yet.

## Layout

```
dsa/go/
├── go.mod                          module tutorials/dsa (go 1.22, no dependencies)
├── Makefile                        test-unit, test-integration, test-regression, test (+ vet, fmt)
├── README.md
├── datastructures/
│   ├── array/                      DynamicArray
│   ├── linkedlist/                 singly linked list (doubly, circular: coming)
│   ├── stack/                      array-backed stack
│   ├── queue/                      circular-buffer queue (deque: coming)
│   ├── binarysearchtree/           unbalanced BST of ints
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
│   ├── graphutil/                  support code: (n, edges, directed) -> adjacency lists (not a lesson)
│   ├── sorting/
│   │   ├── internal/sortcheck/     shared sorting-contract checks for unit tests (not a lesson)
│   │   ├── insertionsort/  mergesort/  quicksort/  heapsort/  countingsort/
│   │   └── bubblesort/ selectionsort/ radixsort/ bucketsort/ shellsort/ timsort/   coming
│   ├── searching/
│   │   ├── linearsearch/  binarysearch/  binarysearchonanswer/
│   │   └── jumpsearch/ interpolationsearch/ exponentialsearch/ ternarysearch/      coming
│   ├── graphtraversal/
│   │   ├── bfs/  dfs/
│   │   └── cycledetection/ connectedcomponents/ bipartitecheck/                    coming
│   ├── shortestpath/
│   │   ├── dijkstra/
│   │   └── bellmanford/ floydwarshall/ astar/                                      coming
│   ├── minimumspanningtree/        kruskal/ prim/                                  coming
│   ├── graphordering/
│   │   ├── topologicalsortkahn/
│   │   └── topologicalsortdfs/ kosaraju/ tarjan/                                   coming
│   ├── dynamicprogramming/
│   │   ├── fibonacci/  knapsack/  longestcommonsubsequence/  coinchange/
│   │   └── longestincreasingsubsequence/ editdistance/ matrixchainmultiplication/  coming
│   ├── greedy/                     activityselection/ fractionalknapsack/ huffmancoding/ jobsequencing/   coming
│   ├── backtracking/               nqueens/ sudokusolver/ permutations/ subsets/ ratinamaze/             coming
│   ├── divideandconquer/           mergesort/ quickselect/ closestpair/ strassen/                        coming
│   ├── twopointers/
│   │   ├── pairsum/  removeduplicates/  containerwithmostwater/  validpalindrome/
│   │   └── threesum/                                                               coming
│   ├── slidingwindow/              maxsumsubarray/ longestsubstringwithoutrepeats/ minimumwindowsubstring/ coming
│   ├── stringmatching/             naive/ kmp/ rabinkarp/ zalgorithm/ manacher/                          coming
│   ├── bitmanipulation/            countsetbits/ poweroftwo/ singlenumber/ bitmasksubsets/               coming
│   └── math/                       gcdlcm/ sieve/ fastpower/ modularinverse/                             coming
└── tests/
    ├── integration/                one scenario per file   (build tag: integration)
    └── regression/                 one file per fixture + named bug tests (build tag: regression)
```

Every category folder has a `README.md` that indexes its algorithms with a
one-line summary and their complexity.

Each lesson folder holds:

| File | Purpose |
|---|---|
| `<name>.go` | the implementation, with a doc comment on every exported name |
| `<name>_test.go` | unit tests (package-internal, so they can check invariants) |
| `example_test.go` | a runnable `Example` that `go test` checks and `go doc` shows |
| `README.md` | what it is, how it works step by step, complexity, when to use it, usage, common mistakes |

## Prerequisites

* Go 1.22 or newer (`go version`). Nothing else: the module has no
  dependencies, so no network access is needed.
* `make` (optional; every target is a single `go` command you can run by
  hand).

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
| Dynamic array | `datastructures/array` | `New`, `Push`, `Get`, `Set`, `Insert`, `Remove`, `IndexOf` | [README](datastructures/array/README.md) |
| Singly linked list | `datastructures/linkedlist` | `PushFront`, `PushBack`, `PopFront`, `PopBack`, `Find`, `Remove`, `Reverse` | [README](datastructures/linkedlist/README.md) |
| Stack | `datastructures/stack` | `Push`, `Pop`, `Peek`, `IsEmpty` | [README](datastructures/stack/README.md) |
| Queue (circular buffer) | `datastructures/queue` | `Enqueue`, `Dequeue`, `Peek`, `IsEmpty` | [README](datastructures/queue/README.md) |
| Binary search tree | `datastructures/binarysearchtree` | `Insert`, `Contains`, `Remove`, `Min`, `Max`, `Height`, `InOrder`, `PreOrder` | [README](datastructures/binarysearchtree/README.md) |
| Sorting | `algorithms/sorting/{insertionsort,mergesort,quicksort,heapsort,countingsort}` | `InsertionSort`, `MergeSort`, `QuickSort`, `HeapSort`, `CountingSort` | [index](algorithms/sorting/README.md) |
| Searching | `algorithms/searching/{linearsearch,binarysearch,binarysearchonanswer}` | `LinearSearch`, `BinarySearch`, `LowerBound`, `SearchRotated`, `IntSqrt` | [index](algorithms/searching/README.md) |
| Graph traversal | `algorithms/graphtraversal/{bfs,dfs}` | `BFS`, `DFS` | [index](algorithms/graphtraversal/README.md) |
| Shortest paths | `algorithms/shortestpath/dijkstra` | `Dijkstra` | [index](algorithms/shortestpath/README.md) |
| Graph ordering | `algorithms/graphordering/topologicalsortkahn` | `TopologicalSort` | [index](algorithms/graphordering/README.md) |
| Dynamic programming | `algorithms/dynamicprogramming/{fibonacci,coinchange,longestcommonsubsequence,knapsack}` | `FibonacciMemo`, `FibonacciBottomUp`, `CoinChange`, `LCS`, `Knapsack` | [index](algorithms/dynamicprogramming/README.md) |
| Two pointers | `algorithms/twopointers/{pairsum,removeduplicates,validpalindrome,containerwithmostwater}` | `PairSum`, `RemoveDuplicates`, `IsPalindrome`, `MaxArea` | [index](algorithms/twopointers/README.md) |
| Coming | `algorithms/{minimumspanningtree,greedy,backtracking,divideandconquer,slidingwindow,stringmatching,bitmanipulation,math}` | | category READMEs |

## What the test suites cover

* **Unit** (next to the code): each lesson alone, including error paths
  (`errors.Is` on every sentinel), white-box invariant checks and one
  runnable example per package. Every sort also passes the shared contract
  in `algorithms/sorting/internal/sortcheck`.
* **Integration** (`tests/integration`, one scenario per file, named
  `algorithms_...` or `datastructures_...`):
  1. every sort's output works with `BinarySearch` and `LowerBound`;
  2. BST in-order equals `MergeSort` of the distinct values;
  3. BFS (on the tutorial queue), DFS and Dijkstra agree on reachability,
     and Kahn's order respects every edge of a random DAG;
  4. reversing a queue with the tutorial stack; linked list → dynamic array
     → merge sort round trip;
  5. coin change and knapsack against brute force on seeded random inputs;
     both Fibonacci variants agree on every valid input;
  6. `RemoveDuplicates(MergeSort(xs))` equals BST in-order of `xs`.
* **Regression** (`tests/regression`): every case of the ten shared fixture
  files, one test file per fixture file (one subtest per case), plus named
  bug tests split into `datastructures_bugs_test.go` and
  `algorithms_bugs_test.go`, such as
  `TestQuickSortOnTenThousandSortedElementsDoesNotDegrade`,
  `TestQueueWrapThenGrowKeepsOrder` and
  `TestBSTRemoveRootWithTwoChildrenUsesSuccessor`.

## Adding a lesson

New lessons only **add** files. You should never need to edit `go.mod`, the
`Makefile`, any `doc.go`, `tests/regression/helpers_test.go`,
`tests/integration/helpers_test.go`, `algorithms/graphutil/`,
`algorithms/sorting/internal/sortcheck/`, or another lesson's files. Go
discovers packages by folder, so there is no central list to update.

1. **Code.** Create `algorithms/<category>/<algorithm>/` (or
   `datastructures/<topic>/`, or a new file in an existing topic folder for a
   variant such as `linkedlist/doubly_linked_list.go`). The package name is
   the folder name. Doc comment on every exported name, Big-O in the doc
   comments, sentinel errors with `errors.Is`, non-nil slices. Graph
   algorithms take `(n int, edges [][]int, directed bool, source int)` where
   relevant and call `graphutil.BuildAdjacency` / `graphutil.CheckVertex`.
2. **README.md** in the lesson folder: what it is, how it works step by
   step, complexity, when to use it, API, usage snippet, common mistakes.
   Then replace the lesson's "coming" row in the category `README.md` with
   a link, summary and complexity (only the owner of that category edits
   it). Leave this language README alone while lessons are added in
   parallel: it is shared, and its tree and topic table are refreshed once
   all lessons have landed.
3. **Unit tests** next to the code: `<name>_test.go` (package-internal) and
   `example_test.go` (package `<name>_test`, with an `// Output:` block).
   A new sort calls `sortcheck.Contract(t, YourSort[int])` and, if generic,
   `sortcheck.Strings(t, YourSort[string])`.
4. **Integration tests**: one new file per scenario in `tests/integration/`,
   named `algorithms_<what>_test.go` or `datastructures_<what>_test.go`,
   starting with `//go:build integration` and `package integration`.
   `randomInts(seed, n, span)` from `helpers_test.go` gives reproducible
   input. All files share one package, so make every top-level name unique
   (prefix helpers with your lesson's name).
5. **Regression tests**: in `tests/regression/`, starting with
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
   * named bug tests go in `algorithms_<algorithm>_bugs_test.go` or
     `datastructures_<topic>_bugs_test.go`, each named after the bug.

   Test names share one package: use `TestFixture<Area><Topic>` and
   `Test<WhatTheBugWas>`.
6. Run `make test`, `make vet` and `make fmt`.
