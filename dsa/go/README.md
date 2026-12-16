# Data structures and algorithms in Go

Ten lessons, each a small Go package with doc comments, a runnable example,
unit tests and a README. The same lessons exist in Java, Python, Node.js,
Rust and R under `dsa/<language>/` with identical folder names, and all of
them are checked against the shared fixtures in `dsa/fixtures/regression/`.

## Layout

```
dsa/go/
├── go.mod                          module tutorials/dsa (go 1.22, no dependencies)
├── Makefile                        test-unit, test-integration, test-regression, test (+ vet, fmt)
├── README.md
├── datastructures/
│   ├── array/                      dynamic_array.go, *_test.go, README.md
│   ├── linkedlist/                 linked_list.go
│   ├── stack/                      stack.go
│   ├── queue/                      queue.go (circular buffer)
│   └── binarysearchtree/           bst.go
├── algorithms/
│   ├── sorting/                    sorting.go (insertion, merge, quick, heap, counting)
│   ├── searching/                  searching.go (linear, binary, lower bound, rotated, isqrt)
│   ├── graph/                      graph.go (BFS, DFS, Dijkstra, topological sort)
│   ├── dynamicprogramming/         dynamic_programming.go (Fibonacci x2, coin change, LCS, knapsack)
│   └── twopointers/                two_pointers.go (pair sum, dedupe, palindrome, max area)
└── tests/
    ├── integration/                several topics together   (build tag: integration)
    └── regression/                 shared JSON fixtures + named bug tests (build tag: regression)
```

Each topic folder holds:

| File | Purpose |
|---|---|
| `<topic>.go` | the implementation, with a doc comment on every exported name |
| `<topic>_test.go` | unit tests (package-internal, so they can check invariants) |
| `example_test.go` | a runnable `Example` that `go test` checks and `go doc` shows |
| `README.md` | concept, when to use it, complexity, API, usage, common mistakes |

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
go test -v -run TestReverse ./datastructures/linkedlist   # one test, verbose
go test -run Example ./...                                # only the examples
go test -cover ./datastructures/... ./algorithms/...      # coverage per package
go doc tutorials/dsa/algorithms/graph Graph.BFS           # read the docs
```

## Go-specific notes

* **Why unit tests sit next to the code.** Go compiles `x_test.go` files
  together with the package in the same folder, so a test can see unexported
  fields (the queue's `head`, the BST's `root`) and check invariants directly.
  That is the Go idiom, so `tests/` only holds the cross-package suites.
  `example_test.go` files use the external `<pkg>_test` package instead, so
  they read exactly like client code.
* **Why build tags for integration and regression.** Every file in
  `tests/integration` and `tests/regression` starts with
  `//go:build integration` or `//go:build regression`, so a plain
  `go test ./...` stays fast. A `doc.go` without a tag keeps each folder a
  valid package, which is why `go test ./...` and `go vet ./...` print
  `[no test files]` for them instead of failing.
* **Errors are values.** Operations that can fail return `(T, error)` or
  `error`, never panic. Each package exports sentinel errors
  (`stack.ErrEmpty`, `array.ErrIndexOutOfRange`, `graph.ErrVertexOutOfRange`,
  ...). Some are wrapped with details via `fmt.Errorf("%w: ...")`, so compare
  with `errors.Is(err, stack.ErrEmpty)`, never with `==`.
* **Generics.** The containers are generic (`stack.New[string]()`), the
  comparison-based sorts and searches use `cmp.Ordered`. The BST is
  `int`-only, as the shared spec asks, to keep the lesson about the tree.
* **Fixture names vs Go names.** Fixture operations are snake_case and map to
  Go's exported CamelCase: `push_back` → `PushBack`, `index_of` → `IndexOf`,
  `to_list` → `ToSlice` (a slice is Go's list). The mapping lives in
  `tests/regression/datastructures_fixtures_test.go`.
* **Nil vs empty slices.** Every function that returns a slice returns a
  non-nil one, so JSON encodes it as `[]` like the fixtures, not `null`.
* **Fixture paths.** The regression helper walks up from the test's working
  directory to `go.mod` and reads `../fixtures/regression/<name>.json`
  relative to it, so the path is the same as in the other languages.
* **`-count=1`.** The Makefile disables Go's test cache because Go does not
  notice when a fixture file outside the module changes.
* **Defaults.** Go has no default arguments, so `add_edge(u, v, w = 1)` is
  `AddEdge(u, v)` plus `AddWeightedEdge(u, v, w)`.

## Topics

| Topic | Package | Main API | Lesson |
|---|---|---|---|
| Dynamic array | `datastructures/array` | `New`, `Push`, `Get`, `Set`, `Insert`, `Remove`, `IndexOf` | [README](datastructures/array/README.md) |
| Singly linked list | `datastructures/linkedlist` | `PushFront`, `PushBack`, `PopFront`, `PopBack`, `Find`, `Remove`, `Reverse` | [README](datastructures/linkedlist/README.md) |
| Stack | `datastructures/stack` | `Push`, `Pop`, `Peek`, `IsEmpty` | [README](datastructures/stack/README.md) |
| Queue (circular buffer) | `datastructures/queue` | `Enqueue`, `Dequeue`, `Peek`, `IsEmpty` | [README](datastructures/queue/README.md) |
| Binary search tree | `datastructures/binarysearchtree` | `Insert`, `Contains`, `Remove`, `Min`, `Max`, `Height`, `InOrder`, `PreOrder` | [README](datastructures/binarysearchtree/README.md) |
| Sorting | `algorithms/sorting` | `InsertionSort`, `MergeSort`, `QuickSort`, `HeapSort`, `CountingSort` | [README](algorithms/sorting/README.md) |
| Searching | `algorithms/searching` | `LinearSearch`, `BinarySearch`, `LowerBound`, `SearchRotated`, `IntSqrt` | [README](algorithms/searching/README.md) |
| Graphs | `algorithms/graph` | `New`, `AddEdge`, `BFS`, `DFS`, `Dijkstra`, `TopologicalSort` | [README](algorithms/graph/README.md) |
| Dynamic programming | `algorithms/dynamicprogramming` | `FibonacciMemo`, `FibonacciBottomUp`, `CoinChange`, `LCS`, `Knapsack` | [README](algorithms/dynamicprogramming/README.md) |
| Two pointers | `algorithms/twopointers` | `PairSum`, `RemoveDuplicates`, `IsPalindrome`, `MaxArea` | [README](algorithms/twopointers/README.md) |

## What the test suites cover

* **Unit** (next to the code): each topic alone, including error paths
  (`errors.Is` on every sentinel), white-box invariant checks and one
  runnable example per package.
* **Integration** (`tests/integration`):
  1. every sort's output works with `BinarySearch` and `LowerBound`;
  2. BST in-order equals `MergeSort` of the distinct values;
  3. BFS (on the tutorial queue), DFS and Dijkstra agree on reachability,
     and Kahn's order respects every edge of a random DAG;
  4. reversing a queue with the tutorial stack; linked list → dynamic array
     → merge sort round trip;
  5. coin change and knapsack against brute force on seeded random inputs;
  6. `RemoveDuplicates(MergeSort(xs))` equals BST in-order of `xs`.
* **Regression** (`tests/regression`): every case of the ten shared fixture
  files (one subtest per case), plus named bug tests such as
  `TestQuickSortOnTenThousandSortedElementsDoesNotDegrade`,
  `TestQueueWrapThenGrowKeepsOrder` and
  `TestBSTRemoveRootWithTwoChildrenUsesSuccessor`.
