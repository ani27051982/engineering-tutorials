# Data structures and algorithms in R

The R track of the tutorials repo. Every lesson here has a twin with the same
folder name in `dsa/java`, `dsa/python`, `dsa/nodejs`, `dsa/go` and
`dsa/rust`, and all six read the same golden cases from
[`../fixtures/regression`](../fixtures/regression). See
[`CONTRIBUTING.md`](../../CONTRIBUTING.md) for the shared conventions.

## Layout
```
dsa/r/
├── load_all.R                 sources every topic file in a fixed order
├── run_tests.R                Rscript run_tests.R <unit|integration|regression|all>
├── Makefile                   test-unit, test-integration, test-regression, test
├── common/                    shared helpers (not a lesson)
│   ├── errors.R               classed conditions: tutorial_index_error, tutorial_empty_error, tutorial_value_error
│   ├── equality.R             values_equal(): 1L equals 1.0
│   └── inputs.R               as_numeric_vector(): input checking for algorithms
├── datastructures/
│   ├── array/                 DynamicArray
│   ├── linkedlist/            LinkedList
│   ├── stack/                 Stack
│   ├── queue/                 Queue (circular buffer)
│   └── binarysearchtree/      BinarySearchTree
├── algorithms/
│   ├── sorting/               insertion, merge, quick, heap, counting sort
│   ├── searching/             linear, binary (leftmost), lower_bound, rotated, integer sqrt
│   ├── graph/                 Graph (BFS, DFS, Dijkstra, Kahn) + MinHeap
│   ├── dynamicprogramming/    fibonacci (memo + bottom-up), coin change, LCS, knapsack
│   └── twopointers/           pair sum, remove duplicates, palindrome, max area
└── tests/
    ├── helpers.R              fixture reader, op-script runner, comparison helpers
    ├── unit/test-*.R          one file per topic
    ├── integration/test-*.R   topics working together
    └── regression/test-*.R    one file per shared fixture + named bug regressions
```
Each topic folder has its own README: concept, when to use it, complexity,
API, a usage example and common mistakes.

## Prerequisites
* R 4.x (developed with 4.3)
* Packages: `R6` (classes), `testthat` (tests), `jsonlite` (fixtures)

```r
install.packages(c("R6", "testthat", "jsonlite"))
```

## Running the tests
From this folder:

| Command | Runs |
|---|---|
| `make test-unit` | `tests/unit`: each topic on its own, edge cases and errors |
| `make test-integration` | `tests/integration`: several topics together |
| `make test-regression` | `tests/regression`: all 10 shared fixtures + named bug regressions |
| `make test` | all three |

Without make: `Rscript run_tests.R unit` (or `integration`, `regression`, `all`).
The runner prints a count line per suite and exits with status 1 if any
test fails or errors, so make and CI stop on failure.

To run one file while you work on it:
```r
source("load_all.R"); source("tests/helpers.R")
testthat::test_file("tests/unit/test-queue.R")
```

## Using the code
```r
source("load_all.R")          # from any working directory: source("path/to/dsa/r/load_all.R")
q <- Queue$new(); q$enqueue(1)
quick_sort(c(3, 1, 2))
g <- Graph$new(3); g$add_edge(0, 1); g$bfs(0)
```
This folder is a set of lessons, not an installable package, so
`load_all.R` plays the role of `library()`: it sources the files in
dependency order (shared helpers, then data structures, then algorithms,
because `BinarySearchTree` and `Graph` reuse `Stack` and `Queue`).

## Language notes (why the R code looks the way it does)
* **0-based positions in the public API.** R counts from 1, but the shared
  fixtures, the other five languages and the `-1` "not found" convention all
  count from 0. So `arr$get(0)` is the first element, `binary_search()`
  returns 0-based indexes, and graph vertices are `0..n-1`. The `+ 1` to reach
  an R vector or list happens inside each function, never in your code.
* **R6 for stateful objects, plain functions otherwise.** Data structures are
  R6 classes (`DynamicArray$new()`, reference semantics, methods with `$`).
  Algorithms are ordinary functions that return new values.
* **Errors are classed conditions** raised with `stop()`: catch a kind of
  failure with `tryCatch(expr, tutorial_empty_error = function(e) ...)` or test
  it with `expect_error(expr, class = "tutorial_index_error")`.
* **Mutators return `NULL` invisibly**, matching the fixtures' `null`.
* **Nodes are environments.** Linked-list and tree nodes need reference
  semantics, which R gives to environments, not lists.
* **R's call stack is shallow** (a C-stack error after roughly a thousand nested
  calls of a typical function). BST traversals and DFS are iterative, using the
  tutorial `Stack`/`Queue`; quick sort recurses only into the smaller part.
  Named regression tests build a 3,000-deep tree and a 10,000-vertex path.
* **Copy-on-modify.** Writing one element of a vector stored in an R6 field
  copies the whole vector. The classes "detach, modify, re-attach" their
  backing list so writes are O(1); the in-place sorts write to a local vector
  with `<<-`. Comments at the top of `dynamic_array.R` and `sorting.R` explain both.
* **Numbers are doubles.** R integers are 32-bit; DP results such as
  `fibonacci(70)` are doubles, exact up to 2^53.
* **Tests location:** R has no "tests next to code" convention outside
  packages, so all tests live under `tests/<suite>/test-*.R` as the
  CONTRIBUTING table says. `tests/helpers.R` is sourced by `run_tests.R`.

## Topics
| Area | Topic | Code | Tests (unit) |
|---|---|---|---|
| Data structures | [Dynamic array](datastructures/array/README.md) | [`dynamic_array.R`](datastructures/array/dynamic_array.R) | [`test-dynamic_array.R`](tests/unit/test-dynamic_array.R) |
| Data structures | [Linked list](datastructures/linkedlist/README.md) | [`linked_list.R`](datastructures/linkedlist/linked_list.R) | [`test-linked_list.R`](tests/unit/test-linked_list.R) |
| Data structures | [Stack](datastructures/stack/README.md) | [`stack.R`](datastructures/stack/stack.R) | [`test-stack.R`](tests/unit/test-stack.R) |
| Data structures | [Queue (circular buffer)](datastructures/queue/README.md) | [`queue.R`](datastructures/queue/queue.R) | [`test-queue.R`](tests/unit/test-queue.R) |
| Data structures | [Binary search tree](datastructures/binarysearchtree/README.md) | [`binary_search_tree.R`](datastructures/binarysearchtree/binary_search_tree.R) | [`test-binary_search_tree.R`](tests/unit/test-binary_search_tree.R) |
| Algorithms | [Sorting](algorithms/sorting/README.md) | [`sorting.R`](algorithms/sorting/sorting.R) | [`test-sorting.R`](tests/unit/test-sorting.R) |
| Algorithms | [Searching](algorithms/searching/README.md) | [`searching.R`](algorithms/searching/searching.R) | [`test-searching.R`](tests/unit/test-searching.R) |
| Algorithms | [Graph](algorithms/graph/README.md) | [`graph.R`](algorithms/graph/graph.R), [`min_heap.R`](algorithms/graph/min_heap.R) | [`test-graph.R`](tests/unit/test-graph.R) |
| Algorithms | [Dynamic programming](algorithms/dynamicprogramming/README.md) | [`dynamic_programming.R`](algorithms/dynamicprogramming/dynamic_programming.R) | [`test-dynamic_programming.R`](tests/unit/test-dynamic_programming.R) |
| Algorithms | [Two pointers](algorithms/twopointers/README.md) | [`two_pointers.R`](algorithms/twopointers/two_pointers.R) | [`test-two_pointers.R`](tests/unit/test-two_pointers.R) |

### Integration tests
| File | What works together |
|---|---|
| [`test-sorting_with_searching.R`](tests/integration/test-sorting_with_searching.R) | every sort's output with `binary_search` and `lower_bound` |
| [`test-bst_with_sorting.R`](tests/integration/test-bst_with_sorting.R) | BST in-order vs `merge_sort`, `remove_duplicates(merge_sort(xs))` vs BST |
| [`test-graph_traversals.R`](tests/integration/test-graph_traversals.R) | BFS (Queue), DFS (Stack) and Dijkstra (MinHeap) reach the same vertices |
| [`test-stack_queue_and_lists.R`](tests/integration/test-stack_queue_and_lists.R) | reverse a queue with a stack; linked list → dynamic array → merge sort |
| [`test-dp_brute_force.R`](tests/integration/test-dp_brute_force.R) | coin change and knapsack against brute force on seeded random inputs |

### Regression tests
`test-fixture-<name>.R` replays each of the 10 shared fixture files;
[`test-bug-regressions.R`](tests/regression/test-bug-regressions.R) holds named
tests for bugs that are easy to reintroduce (quick sort on 10,000 sorted or
equal elements, queue wrap-then-grow, BST root removal with two children,
deep BST and deep DFS versus R's stack, storing `NULL` in a list, leftmost
binary search, exact `fibonacci(70)`).
