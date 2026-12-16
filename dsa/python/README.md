# Data structures and algorithms in Python

Small, fully typed, documented lessons, each in its own folder with a README,
and three test suites (unit, integration, regression). The same lessons exist in
Java, Node.js, Go, Rust and R under `../<language>/` with identical folder names,
so you can compare one idea across languages. The repo-wide rules are in
[`../../CONTRIBUTING.md`](../../CONTRIBUTING.md).

Data structures live in `datastructures/<topic>/`; every algorithm lives in its
own folder `algorithms/<category>/<algorithm>/`. Folders marked *coming* below
are part of the target catalogue but not written yet.

## Layout

```
dsa/python/
├── Makefile                 test-unit / test-integration / test-regression / test
├── pyproject.toml           pytest config: pythonpath ".", markers, --strict-markers
├── requirements-dev.txt     pytest
├── datastructures/
│   ├── array/               DynamicArray                         (dynamic_array.py)
│   ├── linkedlist/          LinkedList (singly); doubly, circular coming
│   ├── stack/               Stack                                (stack.py)
│   ├── queue/               Queue (circular buffer); deque coming
│   ├── binarysearchtree/    BinarySearchTree                     (binary_search_tree.py)
│   ├── hashtable/           coming
│   ├── heap/                coming
│   ├── binarytree/          coming
│   ├── balancedtree/        coming
│   ├── trie/                coming
│   ├── graph/               coming
│   ├── disjointset/         coming
│   ├── rangequery/          coming
│   ├── string/              coming
│   └── matrix/              coming
├── algorithms/
│   ├── graphutil/           support code (not a lesson): plain graph inputs -> adjacency lists
│   ├── sorting/             insertionsort, mergesort, quicksort, heapsort, countingsort
│   │                        (bubblesort, selectionsort, radixsort, bucketsort, shellsort, timsort coming)
│   ├── searching/           linearsearch, binarysearch, binarysearchonanswer
│   │                        (jumpsearch, interpolationsearch, exponentialsearch, ternarysearch coming)
│   ├── graphtraversal/      bfs, dfs   (cycledetection, connectedcomponents, bipartitecheck coming)
│   ├── shortestpath/        dijkstra   (bellmanford, floydwarshall, astar coming)
│   ├── minimumspanningtree/ coming: kruskal, prim
│   ├── graphordering/       topologicalsortkahn   (topologicalsortdfs, kosaraju, tarjan coming)
│   ├── dynamicprogramming/  fibonacci, knapsack, longestcommonsubsequence, coinchange
│   │                        (longestincreasingsubsequence, editdistance, matrixchainmultiplication coming)
│   ├── greedy/              coming: activityselection, fractionalknapsack, huffmancoding, jobsequencing
│   ├── backtracking/        coming: nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/    coming: mergesort, quickselect, closestpair, strassen
│   ├── twopointers/         pairsum, removeduplicates, containerwithmostwater, validpalindrome
│   │                        (threesum coming)
│   ├── slidingwindow/       coming: maxsumsubarray, longestsubstringwithoutrepeats, minimumwindowsubstring
│   ├── stringmatching/      coming: naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/     coming: countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                coming: gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── conftest.py          enforces one suite marker per test, matching its suite folder
    ├── support.py           shared helpers: fixture loader, op-script replayer, sort inputs
    ├── unit/
    │   ├── datastructures/  test_<topic>.py, one file per data structure
    │   └── algorithms/      <category>/test_<algorithm>.py, one file per algorithm
    ├── integration/         test_<area>_<scenario>.py, one file per scenario
    └── regression/          test_fixtures_<area>_<file>.py (one per fixture file)
                             + test_named_bugs_<area>[_...].py
```

Every lesson folder is a package whose `__init__.py` re-exports its public
names, so you write `from datastructures.queue import Queue` or
`from algorithms.sorting.mergesort import merge_sort`. Category packages
(`algorithms/sorting/__init__.py`, ...) and the two top-level packages import
**nothing**, so adding a folder never requires editing a parent file.

## Prerequisites

* Python 3.11 or newer (CI uses 3.12; developed on 3.13). No third-party runtime dependencies.
* pytest: `python3 -m pip install -r requirements-dev.txt`
* GNU make (or run the pytest commands below directly).

## Running the tests

Run from this folder:

| Command | Runs | Same as |
|---|---|---|
| `make test-unit` | each lesson in isolation, edge cases and errors | `python3 -m pytest -m unit` |
| `make test-integration` | several lessons together | `python3 -m pytest -m integration` |
| `make test-regression` | the shared fixture files + named bug tests | `python3 -m pytest -m regression` |
| `make test` | everything | `python3 -m pytest` |

Useful extras: `python3 -m pytest tests/unit/algorithms/sorting -v` (one category),
`python3 -m pytest -k dijkstra` (by name), `make clean` (remove caches).

What each suite covers:

* **Unit**: one file per data structure (`tests/unit/datastructures/test_<topic>.py`) and one
  per algorithm (`tests/unit/algorithms/<category>/test_<algorithm>.py`), plus
  `tests/unit/algorithms/graphutil/test_adjacency.py` for the graph support code.
* **Integration** (one file per scenario, named after its area):
  * every sort's output works with `binary_search` and `lower_bound`: `test_algorithms_sorting_searching.py`;
  * BST in-order equals `merge_sort` of the distinct values: `test_datastructures_bst_mergesort.py`;
  * `remove_duplicates(merge_sort(xs))` equals BST in-order: `test_algorithms_removeduplicates_bst.py`;
  * BFS, DFS and Dijkstra reach the same vertex set: `test_algorithms_graphtraversal_shortestpath.py`;
  * reverse a queue with the stack: `test_datastructures_stack_queue.py`;
  * linked list → dynamic array → merge sort round trip: `test_datastructures_linkedlist_array_mergesort.py`;
  * coin change, knapsack and LCS against brute force: `test_algorithms_dynamicprogramming_bruteforce.py`.
* **Regression**: every case in `../fixtures/regression/datastructures/*.json` and
  `../fixtures/regression/algorithms/*.json`, one test file per fixture file
  (`test_fixtures_datastructures_stack.py`, `test_fixtures_algorithms_sorting.py`, ...),
  and named bug guards in `test_named_bugs_datastructures.py` and
  `test_named_bugs_algorithms.py`, e.g.
  `test_quick_sort_on_10000_sorted_elements_does_not_hit_recursion_limit` and
  `test_queue_wrap_then_grow_keeps_fifo_order`.

## Python-specific notes

* **Suites are selected by marker.** Each test file sets `pytestmark = pytest.mark.unit`
  (or `integration` / `regression`). `--strict-markers` rejects typos, and
  `tests/conftest.py` fails the run if a test has no suite marker, two markers, or a
  marker that does not match the suite folder it sits under (`tests/<suite>/...` at any
  depth), so no test can silently fall out of `make test-unit`.
* **Fixtures** are loaded by their path relative to `dsa/fixtures/regression`, e.g.
  `load_fixture("algorithms/sorting.json")`. Operation names in the JSON are already
  snake_case, so the replayer calls `getattr(obj, op)(*args)` directly. `"error"`
  means the call must raise `IndexError` (bad index, empty container) or `ValueError`
  (min/max of an empty tree). Results are compared strictly: `True` is not accepted
  where `1` is expected.
* **Graph algorithms take plain inputs** `(n, edges, directed, source)`, with edges as
  `[u, v]` or `[u, v, w]`; `algorithms/graphutil` builds the adjacency lists (edge
  insertion order kept, undirected edges appended to both ends at once). BFS and Kahn's
  topological sort use the tutorial `Queue`.
* **Recursion limit.** CPython stops at about 1000 nested calls. The BST, DFS and merge
  sort are therefore written with loops and explicit stacks, and quick sort recurses
  only into the smaller partition. Named regression tests use inputs deeper than the
  limit to prove it.
* **Errors** follow the built-ins: `IndexError` for positions, vertices and empty
  containers (like `list.pop()`), `ValueError` for bad arguments and empty `min`/`max`.
* **Types**: every public function and class is annotated; containers are `Generic[T]`.
  The library type-checks with `mypy --strict algorithms datastructures`.
* **Self-contained lessons**: each algorithm file repeats the few-line `Comparable`
  protocol it needs instead of importing it from a shared module, so one file can be
  read on its own.
* **Teaching vs production**: these classes show *how* things work. In real code use
  `list`, `collections.deque`, `heapq`, `bisect` and `sorted()`.

## Adding a lesson

Several people (or agents) add lessons in parallel, so every lesson lives in files
of its own. For an algorithm `<algorithm>` in category `<category>`:

| What | Where |
|---|---|
| Code | `algorithms/<category>/<algorithm>/<snake_name>.py` with docstrings, type hints and Big-O |
| Package | `algorithms/<category>/<algorithm>/__init__.py` re-exporting the public names (`__all__`) |
| README | `algorithms/<category>/<algorithm>/README.md`: what it is, how it works step by step, complexity, when to use it, usage snippet, common mistakes |
| Category index | your row in `algorithms/<category>/README.md`: turn "coming" into "ready" and link the folder |
| Unit test | `tests/unit/algorithms/<category>/test_<snake_name>.py` (the package `__init__.py` already exists for all 15 categories) |
| Integration test | `tests/integration/test_<area>_<scenario>.py`, one file per scenario, e.g. `test_algorithms_shortestpath_bellmanford_dijkstra.py` |
| Fixture test | `tests/regression/test_fixtures_algorithms_<category>.py` for a new fixture file; for a new sort on the existing `sorting.json`, add `test_fixtures_algorithms_sorting_<algorithm>.py` |
| Named bug test | `tests/regression/test_named_bugs_algorithms_<category>_<algorithm>.py` |

A data structure `<topic>` follows the same pattern: code and README in
`datastructures/<topic>/` (variants are separate files in the same folder), unit
tests in `tests/unit/datastructures/test_<snake_name>.py`, fixture replay in
`tests/regression/test_fixtures_datastructures_<topic>.py`, named bugs in
`tests/regression/test_named_bugs_datastructures_<topic>.py`.

Every test file starts with `pytestmark = pytest.mark.<suite>` matching its folder.

Helpers to call (read-only, from `tests/support.py`):

* `load_fixture("algorithms/<category>.json")` or `load_fixture("datastructures/<topic>.json")`
* `op_script_cases("datastructures/<topic>.json", key="cases")` → `pytest.param` per case, for
  `@pytest.mark.parametrize("case", ...)`; then `run_op_script(obj, case["ops"], case["expected"], case["name"])`
* `assert_same(actual, expected, context)` for JSON-strict comparison
* `SORT_EDGE_CASES` and `random_int_lists(seed)` for sorting unit tests
* graph lessons: `from algorithms.graphutil import build_adjacency, check_vertex`

Files that must **not** need editing when a lesson is added: `algorithms/__init__.py`,
`datastructures/__init__.py`, every `algorithms/<category>/__init__.py`, everything in
`algorithms/graphutil/`, `tests/conftest.py`, `tests/support.py`, every test
package `__init__.py`, the existing `tests/regression/test_fixtures_*.py` and
`test_named_bugs_*.py` files, `Makefile`, `pyproject.toml`, and this README (its
"coming" markers are updated once all lessons have landed).

## Lessons

| Area | Lesson | Folder | Main API |
|---|---|---|---|
| Data structures | Dynamic array | [datastructures/array](datastructures/array/README.md) | `DynamicArray` |
| Data structures | Singly linked list | [datastructures/linkedlist](datastructures/linkedlist/README.md) | `LinkedList` |
| Data structures | Stack | [datastructures/stack](datastructures/stack/README.md) | `Stack` |
| Data structures | Queue (circular buffer) | [datastructures/queue](datastructures/queue/README.md) | `Queue` |
| Data structures | Binary search tree | [datastructures/binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree` |
| Sorting | Insertion sort | [algorithms/sorting/insertionsort](algorithms/sorting/insertionsort/README.md) | `insertion_sort` |
| Sorting | Merge sort | [algorithms/sorting/mergesort](algorithms/sorting/mergesort/README.md) | `merge_sort` |
| Sorting | Quick sort | [algorithms/sorting/quicksort](algorithms/sorting/quicksort/README.md) | `quick_sort` |
| Sorting | Heap sort | [algorithms/sorting/heapsort](algorithms/sorting/heapsort/README.md) | `heap_sort` |
| Sorting | Counting sort | [algorithms/sorting/countingsort](algorithms/sorting/countingsort/README.md) | `counting_sort` |
| Searching | Linear search | [algorithms/searching/linearsearch](algorithms/searching/linearsearch/README.md) | `linear_search` |
| Searching | Binary search | [algorithms/searching/binarysearch](algorithms/searching/binarysearch/README.md) | `binary_search`, `lower_bound`, `search_rotated` |
| Searching | Binary search on the answer | [algorithms/searching/binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | `integer_sqrt` |
| Graph traversal | Breadth-first search | [algorithms/graphtraversal/bfs](algorithms/graphtraversal/bfs/README.md) | `bfs` |
| Graph traversal | Depth-first search | [algorithms/graphtraversal/dfs](algorithms/graphtraversal/dfs/README.md) | `dfs` |
| Shortest path | Dijkstra | [algorithms/shortestpath/dijkstra](algorithms/shortestpath/dijkstra/README.md) | `dijkstra` |
| Graph ordering | Topological sort (Kahn) | [algorithms/graphordering/topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | `topological_sort_kahn` |
| Dynamic programming | Fibonacci | [algorithms/dynamicprogramming/fibonacci](algorithms/dynamicprogramming/fibonacci/README.md) | `fibonacci`, `fibonacci_memo`, `fibonacci_bottom_up` |
| Dynamic programming | Coin change | [algorithms/dynamicprogramming/coinchange](algorithms/dynamicprogramming/coinchange/README.md) | `coin_change` |
| Dynamic programming | Longest common subsequence | [algorithms/dynamicprogramming/longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md) | `lcs` |
| Dynamic programming | 0/1 knapsack | [algorithms/dynamicprogramming/knapsack](algorithms/dynamicprogramming/knapsack/README.md) | `knapsack` |
| Two pointers | Pair sum | [algorithms/twopointers/pairsum](algorithms/twopointers/pairsum/README.md) | `pair_sum` |
| Two pointers | Remove duplicates | [algorithms/twopointers/removeduplicates](algorithms/twopointers/removeduplicates/README.md) | `remove_duplicates` |
| Two pointers | Valid palindrome | [algorithms/twopointers/validpalindrome](algorithms/twopointers/validpalindrome/README.md) | `is_palindrome` |
| Two pointers | Container with most water | [algorithms/twopointers/containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | `max_area` |

Category indexes (including the lessons still to come):
[sorting](algorithms/sorting/README.md), [searching](algorithms/searching/README.md),
[graphtraversal](algorithms/graphtraversal/README.md), [shortestpath](algorithms/shortestpath/README.md),
[minimumspanningtree](algorithms/minimumspanningtree/README.md), [graphordering](algorithms/graphordering/README.md),
[dynamicprogramming](algorithms/dynamicprogramming/README.md), [greedy](algorithms/greedy/README.md),
[backtracking](algorithms/backtracking/README.md), [divideandconquer](algorithms/divideandconquer/README.md),
[twopointers](algorithms/twopointers/README.md), [slidingwindow](algorithms/slidingwindow/README.md),
[stringmatching](algorithms/stringmatching/README.md), [bitmanipulation](algorithms/bitmanipulation/README.md),
[math](algorithms/math/README.md); support code: [graphutil](algorithms/graphutil/README.md).
