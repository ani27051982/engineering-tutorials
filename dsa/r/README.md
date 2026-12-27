# Data structures and algorithms in R

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/r--dsa-r.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/r.yml)

The R track of the tutorials repo. Every lesson here has a twin with the same
folder name in `dsa/java`, `dsa/python`, `dsa/nodejs`, `dsa/go` and
`dsa/rust`, and all six read the same golden cases from
[`../fixtures/regression`](../fixtures/regression). See
[`CONTRIBUTING.md`](../../CONTRIBUTING.md) for the shared conventions.

## Layout
```
dsa/r/
├── load_all.R                 discovers and sources every .R file (see "Adding a lesson")
├── run_tests.R                Rscript run_tests.R <unit|integration|regression|all>
├── Makefile                   test-unit, test-integration, test-regression, test, run-all
├── common/                    shared helpers (not a lesson)
│   ├── errors.R               classed conditions: tutorial_index_error, tutorial_empty_error, tutorial_value_error
│   ├── equality.R             values_equal(): 1L equals 1.0
│   └── inputs.R               as_numeric_vector(), as_whole_count(), require_exact(): number checks
├── datastructures/
│   ├── array/                 DynamicArray
│   ├── linkedlist/            LinkedList (singly), DoublyLinkedList, CircularLinkedList
│   ├── stack/                 Stack
│   ├── queue/                 Queue (circular buffer), Deque
│   ├── binarysearchtree/      BinarySearchTree
│   ├── hashtable/             ChainingHashTable, LinearProbingHashTable
│   ├── heap/                  MinHeap, MaxHeap, PriorityQueue (on BinaryHeap)
│   ├── binarytree/            BinaryTree (traversals, height, mirror, LCA)
│   ├── balancedtree/          AvlTree, RedBlackTree
│   ├── trie/                  Trie
│   ├── graph/                 AdjacencyListGraph, AdjacencyMatrixGraph
│   ├── disjointset/           DisjointSet (union-find)
│   ├── rangequery/            SegmentTree, FenwickTree
│   ├── string/                StringBuilder; reverse_words, is_anagram, rle_encode/decode, ...
│   └── matrix/                matrix_add, matrix_multiply, matrix_transpose, ... (plain functions)
├── algorithms/
│   ├── graphutil/             support code: graphutil_adjacency(), GraphMinHeap (not a lesson)
│   ├── sorting/               bubblesort, selectionsort, insertionsort, mergesort, quicksort,
│   │                          heapsort, countingsort, radixsort, bucketsort, shellsort, timsort
│   ├── searching/             linearsearch, binarysearch, jumpsearch, interpolationsearch,
│   │                          exponentialsearch, ternarysearch, binarysearchonanswer
│   ├── graphtraversal/        bfs, dfs, cycledetection, connectedcomponents, bipartitecheck
│   ├── shortestpath/          dijkstra, bellmanford, floydwarshall, astar
│   ├── minimumspanningtree/   kruskal, prim
│   ├── graphordering/         topologicalsortkahn, topologicalsortdfs, kosaraju, tarjan
│   ├── dynamicprogramming/    fibonacci, knapsack, longestcommonsubsequence,
│   │                          longestincreasingsubsequence, editdistance, coinchange,
│   │                          matrixchainmultiplication
│   ├── greedy/                activityselection, fractionalknapsack, huffmancoding, jobsequencing
│   ├── backtracking/          nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/      mergesort, quickselect, closestpair, strassen
│   ├── twopointers/           pairsum, removeduplicates, containerwithmostwater, threesum,
│   │                          validpalindrome
│   ├── slidingwindow/         maxsumsubarray, longestsubstringwithoutrepeats,
│   │                          minimumwindowsubstring
│   ├── stringmatching/        naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/       countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                  gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── helpers.R              fixture reader, op-script replayer, shared sort checks (read, don't edit)
    ├── ds_fixture_support.R   exact comparison + keyed-script / function-case replay for the newer
    │                          data-structure fixtures (sourced by the tests that need it)
    ├── unit/                  test-<area>_<topic>[_<algorithm or variant>].R, one file per lesson;
    │                          test-main_programs.R runs every lesson's demo
    ├── integration/           test-<area>_<topics>.R, one file per scenario
    └── regression/            test-fixture-<area>_<name>[_...].R (fixture replays),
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

## Running the lessons
Every lesson can be run on its own. The lesson's primary file ends with a
demo block that runs only when the file is executed as a script: it loads
the folder with `load_all.R` (found from the file's own path, so any working
directory works), builds the lesson's object or calls its algorithm on a
small input, and prints one line per step, including an edge case and a
caught error.

```bash
cd dsa/r
Rscript datastructures/array/dynamic_array.R        # one lesson
Rscript algorithms/sorting/mergesort/merge_sort.R
make run-all                                        # every lesson's demo, stops at the first failure
```

Each lesson's README names its file under "How to run". The block is
guarded by `if (sys.nframe() == 0L) { ... }`: `sys.nframe()` is 0 only at a
script's top level, while `load_all.R`, `run_tests.R` and
`dsa_r_check_unique_names()` source the file from inside a function, so for
them the block does nothing and adds no top-level names.
`tests/unit/test-main_programs.R` checks that every lesson folder has exactly
one demo and that each one exits with status 0.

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
  `fibonacci(70)` are doubles, exact up to 2^53. Past that a sum or product is
  rounded without a warning. `knapsack`, `matrix_chain` and `strassen` check it
  (`require_exact()`) and stop; elsewhere keep inputs small enough that every
  sum and product a lesson forms stays below 2^53.
* **Graph algorithms take plain inputs** `(n, edges, directed, source)`,
  e.g. `dijkstra(5, list(c(0, 1, 4), c(1, 2, 1)), directed = TRUE, source = 0)`,
  and build adjacency lists with `algorithms/graphutil`. The graph *data
  structure* lesson lives in `datastructures/graph`.
* **One global namespace.** All files are sourced into the global
  environment, so every top-level name must be unique across the folder;
  the unit test `tests/unit/test-load_all.R` fails on any clash.
* **Tests location:** R has no "tests next to code" convention outside
  packages, so all tests live under `tests/<suite>/test-*.R` as the
  CONTRIBUTING table says. `tests/helpers.R` is sourced by `run_tests.R`.

## Adding a lesson
Nothing central needs editing: `load_all.R`, `run_tests.R`, the `Makefile`,
`tests/helpers.R`, `tests/ds_fixture_support.R`, `common/` and `algorithms/graphutil/` stay as
they are.
Add files only:

| What | Where |
|---|---|
| Algorithm code | `algorithms/<category>/<algorithm>/<snake_case>.R` (roxygen `#'` on every function, Big-O in the doc comment) |
| Algorithm README | `algorithms/<category>/<algorithm>/README.md`; then add a linked row to `algorithms/<category>/README.md` |
| Data-structure code | `datastructures/<topic>/<snake_case>.R` (one file per variant, e.g. `linked_list_doubly.R`) + `README.md` |
| Runnable demo | give the lesson a demo: copy the `if (sys.nframe() == 0L) { ... }` block from the end of another lesson's primary file to the end of yours (for a variant that inherits, the parent's file) and make it exercise your code; add a "How to run" section with `Rscript <path>` to the README. `test-main_programs.R` fails for a lesson folder without exactly one demo |
| Unit tests | `tests/unit/test-algorithms_<category>_<algorithm>.R` or `tests/unit/test-datastructures_<topic>[_<variant>].R` |
| Integration tests | `tests/integration/test-<area>_<topic>_<other topics>.R`, one scenario per file |
| Fixture regression | `tests/regression/test-fixture-<area>_<fixture name>.R`, one per fixture file, e.g. `test-fixture-datastructures_heap.R` for `datastructures/heap.json` |
| Named bug regressions | `tests/regression/test-bugs-<area>_<topic>.R` (leave `test-bugs-algorithms.R` / `test-bugs-datastructures.R` as they are) |
| A new sort against `sorting.json` | `tests/regression/test-fixture-algorithms_sorting_<algorithm>.R` calling `expect_sorts_like_fixture(fn, "fn")`; the existing sorting fixture file stays focused on the existing sorts |

Helpers to call from tests (in `tests/helpers.R`, sourced by `run_tests.R`):
* `read_fixture("algorithms/sorting.json")`: path relative to `dsa/fixtures/regression`.
* `test_fixture_scripts("datastructures/heap.json", function() MinHeap$new(), cases_key = "cases")`:
  one `test_that` per operation-script case; or `run_ops(obj, ops)` +
  `expect_script_matches(actual, expected, name, ops)` for custom shapes.
* `normalize_value(x)` to compare fixture arrays with R vectors.
* `test_sort_contract(fn, "fn")` registers the unit tests every sort must pass.

For the newer data-structure fixtures (keys other than `cases`, constructor `args`, function
cases, exact nested comparison) a test file also sources `tests/ds_fixture_support.R` with
`source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)` and uses
`ds_replay_scripts(path, key, constructor)`, `ds_replay_functions(path, key, fn, fields)` and
`ds_expect_exact(actual, expected)`.

**The load-order rule.** A file may not run top-level code that needs a
definition from another file while it is being sourced: define functions and
R6 classes only (a function body looks up `Queue`, `as_numeric_vector`, ...
when it is called, after everything is loaded). The one exception is R6
inheritance (`inherit = Parent`): the parent must be in the same folder and
its file name must sort before the child's (byte order, e.g.
`linked_list.R` < `linked_list_doubly.R`). Every top-level name must be
unique across the whole folder (`test-load_all.R` checks this), so prefer
specific names (`merge_sort_count_inversions`, not `merge_sort`, in
`divideandconquer/mergesort`) and give private helpers a prefix (`ds_` in the
data structures, `core_` / `more_` in the algorithms). Graph algorithms take plain inputs
`(n, edges, directed, source)` and call `graphutil_adjacency()`.

## Topics
| Area | Topic | Code | Unit tests |
|---|---|---|---|
| Data structures | [Dynamic array](datastructures/array/README.md) | [`dynamic_array.R`](datastructures/array/dynamic_array.R) | [`test-datastructures_array.R`](tests/unit/test-datastructures_array.R) |
| Data structures | [Linked lists](datastructures/linkedlist/README.md) | [`linked_list.R`](datastructures/linkedlist/linked_list.R), [`linked_list_circular.R`](datastructures/linkedlist/linked_list_circular.R), [`linked_list_doubly.R`](datastructures/linkedlist/linked_list_doubly.R) | [`test-datastructures_linkedlist.R`](tests/unit/test-datastructures_linkedlist.R), [`test-datastructures_linkedlist_circular.R`](tests/unit/test-datastructures_linkedlist_circular.R), [`test-datastructures_linkedlist_doubly.R`](tests/unit/test-datastructures_linkedlist_doubly.R) |
| Data structures | [Stack](datastructures/stack/README.md) | [`stack.R`](datastructures/stack/stack.R) | [`test-datastructures_stack.R`](tests/unit/test-datastructures_stack.R) |
| Data structures | [Queue and deque](datastructures/queue/README.md) | [`deque.R`](datastructures/queue/deque.R), [`queue.R`](datastructures/queue/queue.R) | [`test-datastructures_queue.R`](tests/unit/test-datastructures_queue.R), [`test-datastructures_queue_deque.R`](tests/unit/test-datastructures_queue_deque.R) |
| Data structures | [Binary search tree](datastructures/binarysearchtree/README.md) | [`binary_search_tree.R`](datastructures/binarysearchtree/binary_search_tree.R) | [`test-datastructures_binarysearchtree.R`](tests/unit/test-datastructures_binarysearchtree.R) |
| Data structures | [Hash tables](datastructures/hashtable/README.md) | [`chaining_hash_table.R`](datastructures/hashtable/chaining_hash_table.R), [`hash_table_common.R`](datastructures/hashtable/hash_table_common.R), [`linear_probing_hash_table.R`](datastructures/hashtable/linear_probing_hash_table.R) | [`test-datastructures_hashtable.R`](tests/unit/test-datastructures_hashtable.R) |
| Data structures | [Heaps and priority queue](datastructures/heap/README.md) | [`binary_heap.R`](datastructures/heap/binary_heap.R), [`max_heap.R`](datastructures/heap/max_heap.R), [`min_heap.R`](datastructures/heap/min_heap.R), [`priority_queue.R`](datastructures/heap/priority_queue.R) | [`test-datastructures_heap.R`](tests/unit/test-datastructures_heap.R), [`test-datastructures_heap_priorityqueue.R`](tests/unit/test-datastructures_heap_priorityqueue.R) |
| Data structures | [Binary tree](datastructures/binarytree/README.md) | [`binary_tree.R`](datastructures/binarytree/binary_tree.R) | [`test-datastructures_binarytree.R`](tests/unit/test-datastructures_binarytree.R) |
| Data structures | [Balanced trees](datastructures/balancedtree/README.md) | [`avl_tree.R`](datastructures/balancedtree/avl_tree.R), [`balanced_tree_walks.R`](datastructures/balancedtree/balanced_tree_walks.R), [`red_black_tree.R`](datastructures/balancedtree/red_black_tree.R) | [`test-datastructures_balancedtree_avl.R`](tests/unit/test-datastructures_balancedtree_avl.R), [`test-datastructures_balancedtree_redblack.R`](tests/unit/test-datastructures_balancedtree_redblack.R) |
| Data structures | [Trie](datastructures/trie/README.md) | [`trie.R`](datastructures/trie/trie.R) | [`test-datastructures_trie.R`](tests/unit/test-datastructures_trie.R) |
| Data structures | [Graph](datastructures/graph/README.md) | [`adjacency_list_graph.R`](datastructures/graph/adjacency_list_graph.R), [`adjacency_matrix_graph.R`](datastructures/graph/adjacency_matrix_graph.R), [`graph_common.R`](datastructures/graph/graph_common.R) | [`test-datastructures_graph.R`](tests/unit/test-datastructures_graph.R) |
| Data structures | [Disjoint set (union-find)](datastructures/disjointset/README.md) | [`disjoint_set.R`](datastructures/disjointset/disjoint_set.R) | [`test-datastructures_disjointset.R`](tests/unit/test-datastructures_disjointset.R) |
| Data structures | [Range queries](datastructures/rangequery/README.md) | [`fenwick_tree.R`](datastructures/rangequery/fenwick_tree.R), [`range_check.R`](datastructures/rangequery/range_check.R), [`segment_tree.R`](datastructures/rangequery/segment_tree.R) | [`test-datastructures_rangequery_fenwicktree.R`](tests/unit/test-datastructures_rangequery_fenwicktree.R), [`test-datastructures_rangequery_segmenttree.R`](tests/unit/test-datastructures_rangequery_segmenttree.R) |
| Data structures | [Strings](datastructures/string/README.md) | [`is_anagram.R`](datastructures/string/is_anagram.R), [`longest_common_prefix.R`](datastructures/string/longest_common_prefix.R), [`reverse_words.R`](datastructures/string/reverse_words.R), [`run_length_encoding.R`](datastructures/string/run_length_encoding.R), [`string_builder.R`](datastructures/string/string_builder.R), [`string_checks.R`](datastructures/string/string_checks.R) | [`test-datastructures_string_builder.R`](tests/unit/test-datastructures_string_builder.R), [`test-datastructures_string_functions.R`](tests/unit/test-datastructures_string_functions.R) |
| Data structures | [Matrix](datastructures/matrix/README.md) | [`matrix.R`](datastructures/matrix/matrix.R) | [`test-datastructures_matrix.R`](tests/unit/test-datastructures_matrix.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [bubblesort](algorithms/sorting/bubblesort/README.md) | [`bubble_sort.R`](algorithms/sorting/bubblesort/bubble_sort.R) | [`test-algorithms_sorting_bubblesort.R`](tests/unit/test-algorithms_sorting_bubblesort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [selectionsort](algorithms/sorting/selectionsort/README.md) | [`selection_sort.R`](algorithms/sorting/selectionsort/selection_sort.R) | [`test-algorithms_sorting_selectionsort.R`](tests/unit/test-algorithms_sorting_selectionsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [insertionsort](algorithms/sorting/insertionsort/README.md) | [`insertion_sort.R`](algorithms/sorting/insertionsort/insertion_sort.R) | [`test-algorithms_sorting_insertionsort.R`](tests/unit/test-algorithms_sorting_insertionsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [mergesort](algorithms/sorting/mergesort/README.md) | [`merge_sort.R`](algorithms/sorting/mergesort/merge_sort.R) | [`test-algorithms_sorting_mergesort.R`](tests/unit/test-algorithms_sorting_mergesort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [quicksort](algorithms/sorting/quicksort/README.md) | [`quick_sort.R`](algorithms/sorting/quicksort/quick_sort.R) | [`test-algorithms_sorting_quicksort.R`](tests/unit/test-algorithms_sorting_quicksort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [heapsort](algorithms/sorting/heapsort/README.md) | [`heap_sort.R`](algorithms/sorting/heapsort/heap_sort.R) | [`test-algorithms_sorting_heapsort.R`](tests/unit/test-algorithms_sorting_heapsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [countingsort](algorithms/sorting/countingsort/README.md) | [`counting_sort.R`](algorithms/sorting/countingsort/counting_sort.R) | [`test-algorithms_sorting_countingsort.R`](tests/unit/test-algorithms_sorting_countingsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [radixsort](algorithms/sorting/radixsort/README.md) | [`radix_sort.R`](algorithms/sorting/radixsort/radix_sort.R) | [`test-algorithms_sorting_radixsort.R`](tests/unit/test-algorithms_sorting_radixsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [bucketsort](algorithms/sorting/bucketsort/README.md) | [`bucket_sort.R`](algorithms/sorting/bucketsort/bucket_sort.R) | [`test-algorithms_sorting_bucketsort.R`](tests/unit/test-algorithms_sorting_bucketsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [shellsort](algorithms/sorting/shellsort/README.md) | [`shell_sort.R`](algorithms/sorting/shellsort/shell_sort.R) | [`test-algorithms_sorting_shellsort.R`](tests/unit/test-algorithms_sorting_shellsort.R) |
| Algorithms · [sorting](algorithms/sorting/README.md) | [timsort](algorithms/sorting/timsort/README.md) | [`tim_sort.R`](algorithms/sorting/timsort/tim_sort.R) | [`test-algorithms_sorting_timsort.R`](tests/unit/test-algorithms_sorting_timsort.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md) | [`linear_search.R`](algorithms/searching/linearsearch/linear_search.R) | [`test-algorithms_searching_linearsearch.R`](tests/unit/test-algorithms_searching_linearsearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [binarysearch](algorithms/searching/binarysearch/README.md) | [`binary_search.R`](algorithms/searching/binarysearch/binary_search.R) | [`test-algorithms_searching_binarysearch.R`](tests/unit/test-algorithms_searching_binarysearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [jumpsearch](algorithms/searching/jumpsearch/README.md) | [`jump_search.R`](algorithms/searching/jumpsearch/jump_search.R) | [`test-algorithms_searching_jumpsearch.R`](tests/unit/test-algorithms_searching_jumpsearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [interpolationsearch](algorithms/searching/interpolationsearch/README.md) | [`interpolation_search.R`](algorithms/searching/interpolationsearch/interpolation_search.R) | [`test-algorithms_searching_interpolationsearch.R`](tests/unit/test-algorithms_searching_interpolationsearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [exponentialsearch](algorithms/searching/exponentialsearch/README.md) | [`exponential_search.R`](algorithms/searching/exponentialsearch/exponential_search.R) | [`test-algorithms_searching_exponentialsearch.R`](tests/unit/test-algorithms_searching_exponentialsearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [ternarysearch](algorithms/searching/ternarysearch/README.md) | [`ternary_search.R`](algorithms/searching/ternarysearch/ternary_search.R) | [`test-algorithms_searching_ternarysearch.R`](tests/unit/test-algorithms_searching_ternarysearch.R) |
| Algorithms · [searching](algorithms/searching/README.md) | [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | [`integer_sqrt.R`](algorithms/searching/binarysearchonanswer/integer_sqrt.R), [`min_eating_speed.R`](algorithms/searching/binarysearchonanswer/min_eating_speed.R), [`ship_within_days.R`](algorithms/searching/binarysearchonanswer/ship_within_days.R) | [`test-algorithms_searching_binarysearchonanswer.R`](tests/unit/test-algorithms_searching_binarysearchonanswer.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md) | [`bfs.R`](algorithms/graphtraversal/bfs/bfs.R) | [`test-algorithms_graphtraversal_bfs.R`](tests/unit/test-algorithms_graphtraversal_bfs.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [dfs](algorithms/graphtraversal/dfs/README.md) | [`dfs.R`](algorithms/graphtraversal/dfs/dfs.R) | [`test-algorithms_graphtraversal_dfs.R`](tests/unit/test-algorithms_graphtraversal_dfs.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [cycledetection](algorithms/graphtraversal/cycledetection/README.md) | [`has_cycle.R`](algorithms/graphtraversal/cycledetection/has_cycle.R) | [`test-algorithms_graphtraversal_cycledetection.R`](tests/unit/test-algorithms_graphtraversal_cycledetection.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [connectedcomponents](algorithms/graphtraversal/connectedcomponents/README.md) | [`connected_components.R`](algorithms/graphtraversal/connectedcomponents/connected_components.R) | [`test-algorithms_graphtraversal_connectedcomponents.R`](tests/unit/test-algorithms_graphtraversal_connectedcomponents.R) |
| Algorithms · [graphtraversal](algorithms/graphtraversal/README.md) | [bipartitecheck](algorithms/graphtraversal/bipartitecheck/README.md) | [`bipartite.R`](algorithms/graphtraversal/bipartitecheck/bipartite.R) | [`test-algorithms_graphtraversal_bipartitecheck.R`](tests/unit/test-algorithms_graphtraversal_bipartitecheck.R) |
| Algorithms · [shortestpath](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md) | [`dijkstra.R`](algorithms/shortestpath/dijkstra/dijkstra.R) | [`test-algorithms_shortestpath_dijkstra.R`](tests/unit/test-algorithms_shortestpath_dijkstra.R) |
| Algorithms · [shortestpath](algorithms/shortestpath/README.md) | [bellmanford](algorithms/shortestpath/bellmanford/README.md) | [`bellman_ford.R`](algorithms/shortestpath/bellmanford/bellman_ford.R) | [`test-algorithms_shortestpath_bellmanford.R`](tests/unit/test-algorithms_shortestpath_bellmanford.R) |
| Algorithms · [shortestpath](algorithms/shortestpath/README.md) | [floydwarshall](algorithms/shortestpath/floydwarshall/README.md) | [`floyd_warshall.R`](algorithms/shortestpath/floydwarshall/floyd_warshall.R) | [`test-algorithms_shortestpath_floydwarshall.R`](tests/unit/test-algorithms_shortestpath_floydwarshall.R) |
| Algorithms · [shortestpath](algorithms/shortestpath/README.md) | [astar](algorithms/shortestpath/astar/README.md) | [`astar_grid.R`](algorithms/shortestpath/astar/astar_grid.R) | [`test-algorithms_shortestpath_astar.R`](tests/unit/test-algorithms_shortestpath_astar.R) |
| Algorithms · [minimumspanningtree](algorithms/minimumspanningtree/README.md) | [kruskal](algorithms/minimumspanningtree/kruskal/README.md) | [`kruskal.R`](algorithms/minimumspanningtree/kruskal/kruskal.R) | [`test-algorithms_minimumspanningtree_kruskal.R`](tests/unit/test-algorithms_minimumspanningtree_kruskal.R) |
| Algorithms · [minimumspanningtree](algorithms/minimumspanningtree/README.md) | [prim](algorithms/minimumspanningtree/prim/README.md) | [`prim.R`](algorithms/minimumspanningtree/prim/prim.R) | [`test-algorithms_minimumspanningtree_prim.R`](tests/unit/test-algorithms_minimumspanningtree_prim.R) |
| Algorithms · [graphordering](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | [`topological_sort_kahn.R`](algorithms/graphordering/topologicalsortkahn/topological_sort_kahn.R) | [`test-algorithms_graphordering_topologicalsortkahn.R`](tests/unit/test-algorithms_graphordering_topologicalsortkahn.R) |
| Algorithms · [graphordering](algorithms/graphordering/README.md) | [topologicalsortdfs](algorithms/graphordering/topologicalsortdfs/README.md) | [`topological_sort_dfs.R`](algorithms/graphordering/topologicalsortdfs/topological_sort_dfs.R) | [`test-algorithms_graphordering_topologicalsortdfs.R`](tests/unit/test-algorithms_graphordering_topologicalsortdfs.R) |
| Algorithms · [graphordering](algorithms/graphordering/README.md) | [kosaraju](algorithms/graphordering/kosaraju/README.md) | [`kosaraju.R`](algorithms/graphordering/kosaraju/kosaraju.R) | [`test-algorithms_graphordering_kosaraju.R`](tests/unit/test-algorithms_graphordering_kosaraju.R) |
| Algorithms · [graphordering](algorithms/graphordering/README.md) | [tarjan](algorithms/graphordering/tarjan/README.md) | [`tarjan.R`](algorithms/graphordering/tarjan/tarjan.R) | [`test-algorithms_graphordering_tarjan.R`](tests/unit/test-algorithms_graphordering_tarjan.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md) | [`fibonacci.R`](algorithms/dynamicprogramming/fibonacci/fibonacci.R) | [`test-algorithms_dynamicprogramming_fibonacci.R`](tests/unit/test-algorithms_dynamicprogramming_fibonacci.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [knapsack](algorithms/dynamicprogramming/knapsack/README.md) | [`knapsack.R`](algorithms/dynamicprogramming/knapsack/knapsack.R) | [`test-algorithms_dynamicprogramming_knapsack.R`](tests/unit/test-algorithms_dynamicprogramming_knapsack.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md) | [`lcs.R`](algorithms/dynamicprogramming/longestcommonsubsequence/lcs.R) | [`test-algorithms_dynamicprogramming_longestcommonsubsequence.R`](tests/unit/test-algorithms_dynamicprogramming_longestcommonsubsequence.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [longestincreasingsubsequence](algorithms/dynamicprogramming/longestincreasingsubsequence/README.md) | [`longest_increasing_subsequence.R`](algorithms/dynamicprogramming/longestincreasingsubsequence/longest_increasing_subsequence.R) | [`test-algorithms_dynamicprogramming_longestincreasingsubsequence.R`](tests/unit/test-algorithms_dynamicprogramming_longestincreasingsubsequence.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [editdistance](algorithms/dynamicprogramming/editdistance/README.md) | [`edit_distance.R`](algorithms/dynamicprogramming/editdistance/edit_distance.R) | [`test-algorithms_dynamicprogramming_editdistance.R`](tests/unit/test-algorithms_dynamicprogramming_editdistance.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [coinchange](algorithms/dynamicprogramming/coinchange/README.md) | [`coin_change.R`](algorithms/dynamicprogramming/coinchange/coin_change.R) | [`test-algorithms_dynamicprogramming_coinchange.R`](tests/unit/test-algorithms_dynamicprogramming_coinchange.R) |
| Algorithms · [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [matrixchainmultiplication](algorithms/dynamicprogramming/matrixchainmultiplication/README.md) | [`matrix_chain.R`](algorithms/dynamicprogramming/matrixchainmultiplication/matrix_chain.R) | [`test-algorithms_dynamicprogramming_matrixchainmultiplication.R`](tests/unit/test-algorithms_dynamicprogramming_matrixchainmultiplication.R) |
| Algorithms · [greedy](algorithms/greedy/README.md) | [activityselection](algorithms/greedy/activityselection/README.md) | [`activity_selection.R`](algorithms/greedy/activityselection/activity_selection.R) | [`test-algorithms_greedy_activityselection.R`](tests/unit/test-algorithms_greedy_activityselection.R) |
| Algorithms · [greedy](algorithms/greedy/README.md) | [fractionalknapsack](algorithms/greedy/fractionalknapsack/README.md) | [`fractional_knapsack.R`](algorithms/greedy/fractionalknapsack/fractional_knapsack.R) | [`test-algorithms_greedy_fractionalknapsack.R`](tests/unit/test-algorithms_greedy_fractionalknapsack.R) |
| Algorithms · [greedy](algorithms/greedy/README.md) | [huffmancoding](algorithms/greedy/huffmancoding/README.md) | [`huffman_coding.R`](algorithms/greedy/huffmancoding/huffman_coding.R) | [`test-algorithms_greedy_huffmancoding.R`](tests/unit/test-algorithms_greedy_huffmancoding.R) |
| Algorithms · [greedy](algorithms/greedy/README.md) | [jobsequencing](algorithms/greedy/jobsequencing/README.md) | [`job_sequencing.R`](algorithms/greedy/jobsequencing/job_sequencing.R) | [`test-algorithms_greedy_jobsequencing.R`](tests/unit/test-algorithms_greedy_jobsequencing.R) |
| Algorithms · [backtracking](algorithms/backtracking/README.md) | [nqueens](algorithms/backtracking/nqueens/README.md) | [`n_queens.R`](algorithms/backtracking/nqueens/n_queens.R) | [`test-algorithms_backtracking_nqueens.R`](tests/unit/test-algorithms_backtracking_nqueens.R) |
| Algorithms · [backtracking](algorithms/backtracking/README.md) | [sudokusolver](algorithms/backtracking/sudokusolver/README.md) | [`sudoku_solve.R`](algorithms/backtracking/sudokusolver/sudoku_solve.R) | [`test-algorithms_backtracking_sudokusolver.R`](tests/unit/test-algorithms_backtracking_sudokusolver.R) |
| Algorithms · [backtracking](algorithms/backtracking/README.md) | [permutations](algorithms/backtracking/permutations/README.md) | [`permutations.R`](algorithms/backtracking/permutations/permutations.R) | [`test-algorithms_backtracking_permutations.R`](tests/unit/test-algorithms_backtracking_permutations.R) |
| Algorithms · [backtracking](algorithms/backtracking/README.md) | [subsets](algorithms/backtracking/subsets/README.md) | [`subsets.R`](algorithms/backtracking/subsets/subsets.R) | [`test-algorithms_backtracking_subsets.R`](tests/unit/test-algorithms_backtracking_subsets.R) |
| Algorithms · [backtracking](algorithms/backtracking/README.md) | [ratinamaze](algorithms/backtracking/ratinamaze/README.md) | [`rat_in_maze.R`](algorithms/backtracking/ratinamaze/rat_in_maze.R) | [`test-algorithms_backtracking_ratinamaze.R`](tests/unit/test-algorithms_backtracking_ratinamaze.R) |
| Algorithms · [divideandconquer](algorithms/divideandconquer/README.md) | [mergesort](algorithms/divideandconquer/mergesort/README.md) | [`merge_sort_count_inversions.R`](algorithms/divideandconquer/mergesort/merge_sort_count_inversions.R) | [`test-algorithms_divideandconquer_mergesort.R`](tests/unit/test-algorithms_divideandconquer_mergesort.R) |
| Algorithms · [divideandconquer](algorithms/divideandconquer/README.md) | [quickselect](algorithms/divideandconquer/quickselect/README.md) | [`quickselect.R`](algorithms/divideandconquer/quickselect/quickselect.R) | [`test-algorithms_divideandconquer_quickselect.R`](tests/unit/test-algorithms_divideandconquer_quickselect.R) |
| Algorithms · [divideandconquer](algorithms/divideandconquer/README.md) | [closestpair](algorithms/divideandconquer/closestpair/README.md) | [`closest_pair.R`](algorithms/divideandconquer/closestpair/closest_pair.R) | [`test-algorithms_divideandconquer_closestpair.R`](tests/unit/test-algorithms_divideandconquer_closestpair.R) |
| Algorithms · [divideandconquer](algorithms/divideandconquer/README.md) | [strassen](algorithms/divideandconquer/strassen/README.md) | [`strassen.R`](algorithms/divideandconquer/strassen/strassen.R) | [`test-algorithms_divideandconquer_strassen.R`](tests/unit/test-algorithms_divideandconquer_strassen.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md) | [`pair_sum.R`](algorithms/twopointers/pairsum/pair_sum.R) | [`test-algorithms_twopointers_pairsum.R`](tests/unit/test-algorithms_twopointers_pairsum.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [removeduplicates](algorithms/twopointers/removeduplicates/README.md) | [`remove_duplicates.R`](algorithms/twopointers/removeduplicates/remove_duplicates.R) | [`test-algorithms_twopointers_removeduplicates.R`](tests/unit/test-algorithms_twopointers_removeduplicates.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | [`max_area.R`](algorithms/twopointers/containerwithmostwater/max_area.R) | [`test-algorithms_twopointers_containerwithmostwater.R`](tests/unit/test-algorithms_twopointers_containerwithmostwater.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [threesum](algorithms/twopointers/threesum/README.md) | [`three_sum.R`](algorithms/twopointers/threesum/three_sum.R) | [`test-algorithms_twopointers_threesum.R`](tests/unit/test-algorithms_twopointers_threesum.R) |
| Algorithms · [twopointers](algorithms/twopointers/README.md) | [validpalindrome](algorithms/twopointers/validpalindrome/README.md) | [`is_palindrome.R`](algorithms/twopointers/validpalindrome/is_palindrome.R) | [`test-algorithms_twopointers_validpalindrome.R`](tests/unit/test-algorithms_twopointers_validpalindrome.R) |
| Algorithms · [slidingwindow](algorithms/slidingwindow/README.md) | [maxsumsubarray](algorithms/slidingwindow/maxsumsubarray/README.md) | [`max_sum_subarray.R`](algorithms/slidingwindow/maxsumsubarray/max_sum_subarray.R) | [`test-algorithms_slidingwindow_maxsumsubarray.R`](tests/unit/test-algorithms_slidingwindow_maxsumsubarray.R) |
| Algorithms · [slidingwindow](algorithms/slidingwindow/README.md) | [longestsubstringwithoutrepeats](algorithms/slidingwindow/longestsubstringwithoutrepeats/README.md) | [`longest_substring_without_repeats.R`](algorithms/slidingwindow/longestsubstringwithoutrepeats/longest_substring_without_repeats.R) | [`test-algorithms_slidingwindow_longestsubstringwithoutrepeats.R`](tests/unit/test-algorithms_slidingwindow_longestsubstringwithoutrepeats.R) |
| Algorithms · [slidingwindow](algorithms/slidingwindow/README.md) | [minimumwindowsubstring](algorithms/slidingwindow/minimumwindowsubstring/README.md) | [`minimum_window_substring.R`](algorithms/slidingwindow/minimumwindowsubstring/minimum_window_substring.R) | [`test-algorithms_slidingwindow_minimumwindowsubstring.R`](tests/unit/test-algorithms_slidingwindow_minimumwindowsubstring.R) |
| Algorithms · [stringmatching](algorithms/stringmatching/README.md) | [naive](algorithms/stringmatching/naive/README.md) | [`naive_search.R`](algorithms/stringmatching/naive/naive_search.R) | [`test-algorithms_stringmatching_naive.R`](tests/unit/test-algorithms_stringmatching_naive.R) |
| Algorithms · [stringmatching](algorithms/stringmatching/README.md) | [kmp](algorithms/stringmatching/kmp/README.md) | [`kmp_search.R`](algorithms/stringmatching/kmp/kmp_search.R) | [`test-algorithms_stringmatching_kmp.R`](tests/unit/test-algorithms_stringmatching_kmp.R) |
| Algorithms · [stringmatching](algorithms/stringmatching/README.md) | [rabinkarp](algorithms/stringmatching/rabinkarp/README.md) | [`rabin_karp.R`](algorithms/stringmatching/rabinkarp/rabin_karp.R) | [`test-algorithms_stringmatching_rabinkarp.R`](tests/unit/test-algorithms_stringmatching_rabinkarp.R) |
| Algorithms · [stringmatching](algorithms/stringmatching/README.md) | [zalgorithm](algorithms/stringmatching/zalgorithm/README.md) | [`z_algorithm.R`](algorithms/stringmatching/zalgorithm/z_algorithm.R) | [`test-algorithms_stringmatching_zalgorithm.R`](tests/unit/test-algorithms_stringmatching_zalgorithm.R) |
| Algorithms · [stringmatching](algorithms/stringmatching/README.md) | [manacher](algorithms/stringmatching/manacher/README.md) | [`manacher.R`](algorithms/stringmatching/manacher/manacher.R) | [`test-algorithms_stringmatching_manacher.R`](tests/unit/test-algorithms_stringmatching_manacher.R) |
| Algorithms · [bitmanipulation](algorithms/bitmanipulation/README.md) | [countsetbits](algorithms/bitmanipulation/countsetbits/README.md) | [`count_set_bits.R`](algorithms/bitmanipulation/countsetbits/count_set_bits.R) | [`test-algorithms_bitmanipulation_countsetbits.R`](tests/unit/test-algorithms_bitmanipulation_countsetbits.R) |
| Algorithms · [bitmanipulation](algorithms/bitmanipulation/README.md) | [poweroftwo](algorithms/bitmanipulation/poweroftwo/README.md) | [`is_power_of_two.R`](algorithms/bitmanipulation/poweroftwo/is_power_of_two.R) | [`test-algorithms_bitmanipulation_poweroftwo.R`](tests/unit/test-algorithms_bitmanipulation_poweroftwo.R) |
| Algorithms · [bitmanipulation](algorithms/bitmanipulation/README.md) | [singlenumber](algorithms/bitmanipulation/singlenumber/README.md) | [`single_number.R`](algorithms/bitmanipulation/singlenumber/single_number.R) | [`test-algorithms_bitmanipulation_singlenumber.R`](tests/unit/test-algorithms_bitmanipulation_singlenumber.R) |
| Algorithms · [bitmanipulation](algorithms/bitmanipulation/README.md) | [bitmasksubsets](algorithms/bitmanipulation/bitmasksubsets/README.md) | [`bitmask_subsets.R`](algorithms/bitmanipulation/bitmasksubsets/bitmask_subsets.R) | [`test-algorithms_bitmanipulation_bitmasksubsets.R`](tests/unit/test-algorithms_bitmanipulation_bitmasksubsets.R) |
| Algorithms · [math](algorithms/math/README.md) | [gcdlcm](algorithms/math/gcdlcm/README.md) | [`gcd_lcm.R`](algorithms/math/gcdlcm/gcd_lcm.R) | [`test-algorithms_math_gcdlcm.R`](tests/unit/test-algorithms_math_gcdlcm.R) |
| Algorithms · [math](algorithms/math/README.md) | [sieve](algorithms/math/sieve/README.md) | [`sieve.R`](algorithms/math/sieve/sieve.R) | [`test-algorithms_math_sieve.R`](tests/unit/test-algorithms_math_sieve.R) |
| Algorithms · [math](algorithms/math/README.md) | [fastpower](algorithms/math/fastpower/README.md) | [`fast_power.R`](algorithms/math/fastpower/fast_power.R) | [`test-algorithms_math_fastpower.R`](tests/unit/test-algorithms_math_fastpower.R) |
| Algorithms · [math](algorithms/math/README.md) | [modularinverse](algorithms/math/modularinverse/README.md) | [`mod_inverse.R`](algorithms/math/modularinverse/mod_inverse.R) | [`test-algorithms_math_modularinverse.R`](tests/unit/test-algorithms_math_modularinverse.R) |
| Support | [graphutil](algorithms/graphutil/README.md) | [`adjacency.R`](algorithms/graphutil/adjacency.R), [`graph_min_heap.R`](algorithms/graphutil/graph_min_heap.R) | [`test-algorithms_graphutil.R`](tests/unit/test-algorithms_graphutil.R) |

### Integration tests (one scenario per file)
| File | What works together |
|---|---|
| [`test-algorithms_sorting_searching.R`](tests/integration/test-algorithms_sorting_searching.R) | every sort's output with `binary_search` and `lower_bound` |
| [`test-algorithms_sorting_allsorts.R`](tests/integration/test-algorithms_sorting_allsorts.R) | all 11 sorts agree; the stable `*_by_key` variants agree on records |
| [`test-algorithms_searching_sortedsearches.R`](tests/integration/test-algorithms_searching_sortedsearches.R) | jump, interpolation and exponential search agree with `binary_search` |
| [`test-datastructures_binarysearchtree_sorting.R`](tests/integration/test-datastructures_binarysearchtree_sorting.R) | BST in-order vs `merge_sort` / `quick_sort` |
| [`test-algorithms_twopointers_binarysearchtree.R`](tests/integration/test-algorithms_twopointers_binarysearchtree.R) | `remove_duplicates(merge_sort(xs))` vs BST in-order |
| [`test-datastructures_balancedtree_binarysearchtree.R`](tests/integration/test-datastructures_balancedtree_binarysearchtree.R) | AVL, red-black and BST in-order agree |
| [`test-algorithms_graphtraversal_shortestpath.R`](tests/integration/test-algorithms_graphtraversal_shortestpath.R) | `bfs` (Queue), `dfs` (Stack) and `dijkstra` (GraphMinHeap) reach the same vertices |
| [`test-algorithms_shortestpath_allpairs.R`](tests/integration/test-algorithms_shortestpath_allpairs.R) | Bellman-Ford, Dijkstra and Floyd-Warshall agree |
| [`test-algorithms_minimumspanningtree_kruskal_prim.R`](tests/integration/test-algorithms_minimumspanningtree_kruskal_prim.R) | Kruskal and Prim: same weight, consistent with `connected_components` |
| [`test-algorithms_graphordering_scc_topological.R`](tests/integration/test-algorithms_graphordering_scc_topological.R) | Kosaraju vs Tarjan; topological sorts valid exactly when acyclic |
| [`test-datastructures_graph_disjointset_bfs.R`](tests/integration/test-datastructures_graph_disjointset_bfs.R) | graph data structure, disjoint set and `bfs` agree on connectivity |
| [`test-datastructures_stack_queue.R`](tests/integration/test-datastructures_stack_queue.R) | reverse a queue with a stack; bracket matching |
| [`test-datastructures_linkedlist_array_sorting.R`](tests/integration/test-datastructures_linkedlist_array_sorting.R) | linked list → dynamic array → merge sort round trip |
| [`test-datastructures_linkedlist_queue_variants.R`](tests/integration/test-datastructures_linkedlist_queue_variants.R) | deque, doubly and circular linked lists behave identically |
| [`test-datastructures_hashtable_builtin.R`](tests/integration/test-datastructures_hashtable_builtin.R) | both hash tables vs an R environment |
| [`test-datastructures_heap_sorting.R`](tests/integration/test-datastructures_heap_sorting.R) | heap drain vs `heap_sort` / `merge_sort` |
| [`test-datastructures_rangequery_bruteforce.R`](tests/integration/test-datastructures_rangequery_bruteforce.R) | segment tree and Fenwick tree vs brute force |
| [`test-datastructures_trie_sorting.R`](tests/integration/test-datastructures_trie_sorting.R) | trie autocomplete vs a sorted word list |
| [`test-algorithms_dynamicprogramming_bruteforce.R`](tests/integration/test-algorithms_dynamicprogramming_bruteforce.R) | coin change and knapsack against brute force on seeded random inputs |
| [`test-algorithms_dynamicprogramming_lis_editdistance_matrixchain_bruteforce.R`](tests/integration/test-algorithms_dynamicprogramming_lis_editdistance_matrixchain_bruteforce.R) | LIS, edit distance and matrix chain against brute force |
| [`test-algorithms_greedy_dynamicprogramming.R`](tests/integration/test-algorithms_greedy_dynamicprogramming.R) | greedy lessons vs DP and brute force |
| [`test-algorithms_slidingwindow_twopointers_bruteforce.R`](tests/integration/test-algorithms_slidingwindow_twopointers_bruteforce.R) | sliding-window lessons and `three_sum` vs brute force |
| [`test-algorithms_divideandconquer_quickselect_sorting.R`](tests/integration/test-algorithms_divideandconquer_quickselect_sorting.R) | quickselect and inversion counting vs the sorting lessons |
| [`test-algorithms_divideandconquer_strassen_naive.R`](tests/integration/test-algorithms_divideandconquer_strassen_naive.R) | Strassen vs the schoolbook product and `%*%` |
| [`test-algorithms_stringmatching_naive_kmp_rabinkarp_zalgorithm.R`](tests/integration/test-algorithms_stringmatching_naive_kmp_rabinkarp_zalgorithm.R) | the four string searches agree |
| [`test-algorithms_backtracking_bitmanipulation_subsets.R`](tests/integration/test-algorithms_backtracking_bitmanipulation_subsets.R) | backtracking subsets vs bitmask subsets |
| [`test-algorithms_math_fastpower_modularinverse_sieve.R`](tests/integration/test-algorithms_math_fastpower_modularinverse_sieve.R) | the math lessons agree with each other |

### Regression tests
`test-fixture-datastructures_<name>[_...].R` and `test-fixture-algorithms_<name>[_...].R` replay
every shared fixture file under `datastructures/` and `algorithms/` (at least one test file per
fixture file; the graph lessons replay `graphtraversal.json`, `shortestpath.json`,
`minimumspanningtree.json` and `graphordering.json`).
[`test-bugs-datastructures.R`](tests/regression/test-bugs-datastructures.R),
[`test-bugs-algorithms.R`](tests/regression/test-bugs-algorithms.R) and the per-topic
`test-bugs-<area>_<topic>.R` files hold named tests for bugs that are easy to reintroduce (quick
sort on 10,000 sorted or equal elements, queue wrap-then-grow, BST root removal with two
children, deep BST and deep DFS versus R's stack, storing `NULL` in a list, leftmost binary
search, exact `fibonacci(70)`, and one file per newer topic or category).
