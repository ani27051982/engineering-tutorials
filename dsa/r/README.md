# Data structures and algorithms in R

The R track of the tutorials repo. Every lesson here has a twin with the same
folder name in `dsa/java`, `dsa/python`, `dsa/nodejs`, `dsa/go` and
`dsa/rust`, and all six read the same golden cases from
[`../fixtures/regression`](../fixtures/regression). See
[`CONTRIBUTING.md`](../../CONTRIBUTING.md) for the shared conventions.

## Layout
Topics marked *(coming)* are planned (see the catalogue) but not built yet;
data-structure folders marked *(coming)* do not exist yet, algorithm
category folders do (with a README listing what is coming).
```
dsa/r/
├── load_all.R                 discovers and sources every .R file (see "Adding a lesson")
├── run_tests.R                Rscript run_tests.R <unit|integration|regression|all>
├── Makefile                   test-unit, test-integration, test-regression, test
├── common/                    shared helpers (not a lesson)
│   ├── errors.R               classed conditions: tutorial_index_error, tutorial_empty_error, tutorial_value_error
│   ├── equality.R             values_equal(): 1L equals 1.0
│   └── inputs.R               as_numeric_vector(), as_whole_count(): input checking
├── datastructures/
│   ├── array/                 DynamicArray
│   ├── linkedlist/            LinkedList (singly); doubly, circular (coming)
│   ├── stack/                 Stack
│   ├── queue/                 Queue (circular buffer); deque (coming)
│   ├── binarysearchtree/      BinarySearchTree
│   ├── hashtable/             (coming) separate chaining, linear probing
│   ├── heap/                  (coming) min-heap, max-heap, priority queue
│   ├── binarytree/            (coming) traversals, height, mirror, LCA
│   ├── balancedtree/          (coming) AVL, red-black
│   ├── trie/                  (coming)
│   ├── graph/                 (coming) adjacency list, adjacency matrix
│   ├── disjointset/           (coming) union-find
│   ├── rangequery/            (coming) segment tree, Fenwick tree
│   ├── string/                (coming) string builder and string exercises
│   └── matrix/                (coming) Matrix operations
├── algorithms/
│   ├── graphutil/             support code: graphutil_adjacency(), GraphMinHeap (not a lesson)
│   ├── sorting/               insertionsort, mergesort, quicksort, heapsort, countingsort;
│   │                          bubblesort, selectionsort, radixsort, bucketsort, shellsort, timsort (coming)
│   ├── searching/             linearsearch, binarysearch, binarysearchonanswer;
│   │                          jumpsearch, interpolationsearch, exponentialsearch, ternarysearch (coming)
│   ├── graphtraversal/        bfs, dfs; cycledetection, connectedcomponents, bipartitecheck (coming)
│   ├── shortestpath/          dijkstra; bellmanford, floydwarshall, astar (coming)
│   ├── minimumspanningtree/   (coming) kruskal, prim
│   ├── graphordering/         topologicalsortkahn; topologicalsortdfs, kosaraju, tarjan (coming)
│   ├── dynamicprogramming/    fibonacci, coinchange, longestcommonsubsequence, knapsack;
│   │                          longestincreasingsubsequence, editdistance, matrixchainmultiplication (coming)
│   ├── greedy/                (coming) activityselection, fractionalknapsack, huffmancoding, jobsequencing
│   ├── backtracking/          (coming) nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/      (coming) mergesort (inversions), quickselect, closestpair, strassen
│   ├── twopointers/           pairsum, removeduplicates, validpalindrome, containerwithmostwater; threesum (coming)
│   ├── slidingwindow/         (coming) maxsumsubarray, longestsubstringwithoutrepeats, minimumwindowsubstring
│   ├── stringmatching/        (coming) naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/       (coming) countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                  (coming) gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── helpers.R              fixture reader, op-script replayer, shared sort checks (read, don't edit)
    ├── unit/                  test-<area>_<topic>[_<algorithm>].R, one file per lesson
    ├── integration/           test-<area>_<topics>.R, one file per scenario
    └── regression/            test-fixture-<area>_<name>.R (one per fixture file),
                               test-bugs-<area>[_<topic>].R (named bug regressions)
```
Every algorithm lives in `algorithms/<category>/<algorithm>/` with its code
and a README (what it is, how it works step by step, complexity, when to use
it, usage, common mistakes); every category folder has a README indexing its
algorithms. Every data-structure folder has its own README too.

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
| `make test-regression` | `tests/regression`: every shared fixture file + named bug regressions |
| `make test` | all three |

Without make: `Rscript run_tests.R unit` (or `integration`, `regression`, `all`).
The runner prints a count line per suite and exits with status 1 if any
test fails or errors, so make and CI stop on failure.

To run one file while you work on it:
```r
source("load_all.R"); source("tests/helpers.R")
testthat::test_file("tests/unit/test-datastructures_queue.R")
```

## Using the code
```r
source("load_all.R")          # from any working directory: source("path/to/dsa/r/load_all.R")
q <- Queue$new(); q$enqueue(1)
quick_sort(c(3, 1, 2))
bfs(3, list(c(0, 1), c(1, 2)), directed = FALSE, source = 0)   # 0 1 2
```
This folder is a set of lessons, not an installable package, so
`load_all.R` plays the role of `library()`. It **discovers** the files
instead of listing them, in this order: `common/*.R`, every `.R` file under
`datastructures/` (recursively, sorted by path in C-locale byte order),
`algorithms/graphutil/`, then every other `.R` file under `algorithms/`
(recursively, sorted). A new lesson file is therefore loaded without editing
`load_all.R`; see the rule in "Adding a lesson".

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
  with `<<-`. Comments at the top of `dynamic_array.R` and `quick_sort.R` explain both.
* **Numbers are doubles.** R integers are 32-bit; DP results such as
  `fibonacci(70)` are doubles, exact up to 2^53.
* **Graph algorithms take plain inputs** `(n, edges, directed, source)`,
  e.g. `dijkstra(5, list(c(0, 1, 4), c(1, 2, 1)), directed = TRUE, source = 0)`,
  and build adjacency lists with `algorithms/graphutil`. The graph *data
  structure* lesson (coming) lives in `datastructures/graph`.
* **One global namespace.** All files are sourced into the global
  environment, so every top-level name must be unique across the folder;
  the unit test `tests/unit/test-load_all.R` fails on any clash.
* **Tests location:** R has no "tests next to code" convention outside
  packages, so all tests live under `tests/<suite>/test-*.R` as the
  CONTRIBUTING table says. `tests/helpers.R` is sourced by `run_tests.R`.

## Adding a lesson
Nothing central needs editing: `load_all.R`, `run_tests.R`, the `Makefile`,
`tests/helpers.R`, `common/` and `algorithms/graphutil/` stay as they are.
Add files only:

| What | Where |
|---|---|
| Algorithm code | `algorithms/<category>/<algorithm>/<snake_case>.R` (roxygen `#'` on every function, Big-O in the doc comment) |
| Algorithm README | `algorithms/<category>/<algorithm>/README.md`; then mark it built in `algorithms/<category>/README.md` |
| Data-structure code | `datastructures/<topic>/<snake_case>.R` (one file per variant, e.g. `linked_list_doubly.R`) + `README.md` |
| Unit tests | `tests/unit/test-algorithms_<category>_<algorithm>.R` or `tests/unit/test-datastructures_<topic>[_<variant>].R` |
| Integration tests | `tests/integration/test-<area>_<topic>_<other topics>.R`, one scenario per file |
| Fixture regression | `tests/regression/test-fixture-<area>_<fixture name>.R`, one per fixture file, e.g. `test-fixture-datastructures_heap.R` for `datastructures/heap.json` |
| Named bug regressions | `tests/regression/test-bugs-<area>_<topic>.R` (leave `test-bugs-algorithms.R` / `test-bugs-datastructures.R` as they are) |
| A new sort against `sorting.json` | `tests/regression/test-fixture-algorithms_sorting_<algorithm>.R` calling `expect_sorts_like_fixture(fn, "fn")`; the existing sorting fixture file stays focused on the existing sorts |

Helpers to call from tests (all in `tests/helpers.R`):
* `read_fixture("algorithms/sorting.json")`: path relative to `dsa/fixtures/regression`.
* `test_fixture_scripts("datastructures/heap.json", function() MinHeap$new(), cases_key = "cases")`:
  one `test_that` per operation-script case; or `run_ops(obj, ops)` +
  `expect_script_matches(actual, expected, name, ops)` for custom shapes.
* `normalize_value(x)` to compare fixture arrays with R vectors.
* `test_sort_contract(fn, "fn")` registers the unit tests every sort must pass.

**The load-order rule.** A file may not run top-level code that needs a
definition from another file while it is being sourced: define functions and
R6 classes only (a function body looks up `Queue`, `as_numeric_vector`, ...
when it is called, after everything is loaded). The one exception is R6
inheritance (`inherit = Parent`): the parent must be in the same folder and
its file name must sort before the child's (byte order, e.g.
`linked_list.R` < `linked_list_doubly.R`). Every top-level name must be
unique across the whole folder (`test-load_all.R` checks this), so prefer
specific names (`count_inversions`, not `merge_sort`, in
`divideandconquer/mergesort`). Graph algorithms take plain inputs
`(n, edges, directed, source)` and call `graphutil_adjacency()`.

## Topics
| Area | Topic | Code | Unit tests |
|---|---|---|---|
| Data structures | [Dynamic array](datastructures/array/README.md) | [`dynamic_array.R`](datastructures/array/dynamic_array.R) | [`test-datastructures_array.R`](tests/unit/test-datastructures_array.R) |
| Data structures | [Linked list](datastructures/linkedlist/README.md) | [`linked_list.R`](datastructures/linkedlist/linked_list.R) | [`test-datastructures_linkedlist.R`](tests/unit/test-datastructures_linkedlist.R) |
| Data structures | [Stack](datastructures/stack/README.md) | [`stack.R`](datastructures/stack/stack.R) | [`test-datastructures_stack.R`](tests/unit/test-datastructures_stack.R) |
| Data structures | [Queue (circular buffer)](datastructures/queue/README.md) | [`queue.R`](datastructures/queue/queue.R) | [`test-datastructures_queue.R`](tests/unit/test-datastructures_queue.R) |
| Data structures | [Binary search tree](datastructures/binarysearchtree/README.md) | [`binary_search_tree.R`](datastructures/binarysearchtree/binary_search_tree.R) | [`test-datastructures_binarysearchtree.R`](tests/unit/test-datastructures_binarysearchtree.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [insertionsort](algorithms/sorting/insertionsort/README.md) | [`insertion_sort.R`](algorithms/sorting/insertionsort/insertion_sort.R) | [`test-algorithms_sorting_insertionsort.R`](tests/unit/test-algorithms_sorting_insertionsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [mergesort](algorithms/sorting/mergesort/README.md) | [`merge_sort.R`](algorithms/sorting/mergesort/merge_sort.R) | [`test-algorithms_sorting_mergesort.R`](tests/unit/test-algorithms_sorting_mergesort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [quicksort](algorithms/sorting/quicksort/README.md) | [`quick_sort.R`](algorithms/sorting/quicksort/quick_sort.R) | [`test-algorithms_sorting_quicksort.R`](tests/unit/test-algorithms_sorting_quicksort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [heapsort](algorithms/sorting/heapsort/README.md) | [`heap_sort.R`](algorithms/sorting/heapsort/heap_sort.R) | [`test-algorithms_sorting_heapsort.R`](tests/unit/test-algorithms_sorting_heapsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [countingsort](algorithms/sorting/countingsort/README.md) | [`counting_sort.R`](algorithms/sorting/countingsort/counting_sort.R) | [`test-algorithms_sorting_countingsort.R`](tests/unit/test-algorithms_sorting_countingsort.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md) | [`linear_search.R`](algorithms/searching/linearsearch/linear_search.R) | [`test-algorithms_searching_linearsearch.R`](tests/unit/test-algorithms_searching_linearsearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [binarysearch](algorithms/searching/binarysearch/README.md) | [`binary_search.R`](algorithms/searching/binarysearch/binary_search.R) | [`test-algorithms_searching_binarysearch.R`](tests/unit/test-algorithms_searching_binarysearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | [`integer_sqrt.R`](algorithms/searching/binarysearchonanswer/integer_sqrt.R) | [`test-algorithms_searching_binarysearchonanswer.R`](tests/unit/test-algorithms_searching_binarysearchonanswer.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md) | [`bfs.R`](algorithms/graphtraversal/bfs/bfs.R) | [`test-algorithms_graphtraversal_bfs.R`](tests/unit/test-algorithms_graphtraversal_bfs.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [dfs](algorithms/graphtraversal/dfs/README.md) | [`dfs.R`](algorithms/graphtraversal/dfs/dfs.R) | [`test-algorithms_graphtraversal_dfs.R`](tests/unit/test-algorithms_graphtraversal_dfs.R) |
| Algorithms · [shortestpath](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md) | [`dijkstra.R`](algorithms/shortestpath/dijkstra/dijkstra.R) | [`test-algorithms_shortestpath_dijkstra.R`](tests/unit/test-algorithms_shortestpath_dijkstra.R) |
| Algorithms · [graphordering](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | [`topological_sort_kahn.R`](algorithms/graphordering/topologicalsortkahn/topological_sort_kahn.R) | [`test-algorithms_graphordering_topologicalsortkahn.R`](tests/unit/test-algorithms_graphordering_topologicalsortkahn.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md) | [`fibonacci.R`](algorithms/dynamicprogramming/fibonacci/fibonacci.R) | [`test-algorithms_dynamicprogramming_fibonacci.R`](tests/unit/test-algorithms_dynamicprogramming_fibonacci.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [coinchange](algorithms/dynamicprogramming/coinchange/README.md) | [`coin_change.R`](algorithms/dynamicprogramming/coinchange/coin_change.R) | [`test-algorithms_dynamicprogramming_coinchange.R`](tests/unit/test-algorithms_dynamicprogramming_coinchange.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md) | [`lcs.R`](algorithms/dynamicprogramming/longestcommonsubsequence/lcs.R) | [`test-algorithms_dynamicprogramming_longestcommonsubsequence.R`](tests/unit/test-algorithms_dynamicprogramming_longestcommonsubsequence.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [knapsack](algorithms/dynamicprogramming/knapsack/README.md) | [`knapsack.R`](algorithms/dynamicprogramming/knapsack/knapsack.R) | [`test-algorithms_dynamicprogramming_knapsack.R`](tests/unit/test-algorithms_dynamicprogramming_knapsack.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md) | [`pair_sum.R`](algorithms/twopointers/pairsum/pair_sum.R) | [`test-algorithms_twopointers_pairsum.R`](tests/unit/test-algorithms_twopointers_pairsum.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [removeduplicates](algorithms/twopointers/removeduplicates/README.md) | [`remove_duplicates.R`](algorithms/twopointers/removeduplicates/remove_duplicates.R) | [`test-algorithms_twopointers_removeduplicates.R`](tests/unit/test-algorithms_twopointers_removeduplicates.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [validpalindrome](algorithms/twopointers/validpalindrome/README.md) | [`is_palindrome.R`](algorithms/twopointers/validpalindrome/is_palindrome.R) | [`test-algorithms_twopointers_validpalindrome.R`](tests/unit/test-algorithms_twopointers_validpalindrome.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | [`max_area.R`](algorithms/twopointers/containerwithmostwater/max_area.R) | [`test-algorithms_twopointers_containerwithmostwater.R`](tests/unit/test-algorithms_twopointers_containerwithmostwater.R) |
| Support | [graphutil](algorithms/graphutil/README.md) | [`adjacency.R`](algorithms/graphutil/adjacency.R), [`graph_min_heap.R`](algorithms/graphutil/graph_min_heap.R) | [`test-algorithms_graphutil.R`](tests/unit/test-algorithms_graphutil.R) |

The categories with nothing built yet ([greedy](algorithms/greedy/README.md),
[backtracking](algorithms/backtracking/README.md),
[divideandconquer](algorithms/divideandconquer/README.md),
[slidingwindow](algorithms/slidingwindow/README.md),
[stringmatching](algorithms/stringmatching/README.md),
[bitmanipulation](algorithms/bitmanipulation/README.md),
[math](algorithms/math/README.md),
[minimumspanningtree](algorithms/minimumspanningtree/README.md)) have a
README listing what is coming.

### Integration tests (one scenario per file)
| File | What works together |
|---|---|
| [`test-algorithms_sorting_searching.R`](tests/integration/test-algorithms_sorting_searching.R) | every existing sort's output with `binary_search` and `lower_bound` |
| [`test-datastructures_binarysearchtree_sorting.R`](tests/integration/test-datastructures_binarysearchtree_sorting.R) | BST in-order vs `merge_sort` / `quick_sort` |
| [`test-algorithms_twopointers_binarysearchtree.R`](tests/integration/test-algorithms_twopointers_binarysearchtree.R) | `remove_duplicates(merge_sort(xs))` vs BST in-order |
| [`test-algorithms_graphtraversal_shortestpath.R`](tests/integration/test-algorithms_graphtraversal_shortestpath.R) | `bfs` (Queue), `dfs` (Stack) and `dijkstra` (GraphMinHeap) reach the same vertices |
| [`test-datastructures_stack_queue.R`](tests/integration/test-datastructures_stack_queue.R) | reverse a queue with a stack; bracket matching |
| [`test-datastructures_linkedlist_array_sorting.R`](tests/integration/test-datastructures_linkedlist_array_sorting.R) | linked list → dynamic array → merge sort round trip |
| [`test-algorithms_dynamicprogramming_bruteforce.R`](tests/integration/test-algorithms_dynamicprogramming_bruteforce.R) | coin change and knapsack against brute force on seeded random inputs |

### Regression tests
`test-fixture-datastructures_<name>.R` and `test-fixture-algorithms_<name>.R`
replay the shared fixture files `datastructures/<name>.json` and
`algorithms/<name>.json` (the graph fixture runs against `bfs`, `dfs`,
`dijkstra` and `topological_sort_kahn`).
[`test-bugs-datastructures.R`](tests/regression/test-bugs-datastructures.R)
and [`test-bugs-algorithms.R`](tests/regression/test-bugs-algorithms.R) hold
named tests for bugs that are easy to reintroduce (quick sort on 10,000
sorted or equal elements, queue wrap-then-grow, BST root removal with two
children, deep BST and deep DFS versus R's stack, storing `NULL` in a list,
leftmost binary search, exact `fibonacci(70)`).
