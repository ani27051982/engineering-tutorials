# Data structures and algorithms in Python

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/python--dsa-python.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/python.yml)

Small, fully typed, documented lessons, each in its own folder with a README,
and three test suites (unit, integration, regression). The same lessons exist in
Java, Node.js, Go, Rust and R under `../<language>/` with identical folder names,
so you can compare one idea across languages. The repo-wide rules are in
[`../../CONTRIBUTING.md`](../../CONTRIBUTING.md).

Data structures live in `datastructures/<topic>/` (15 topics, variants as
separate files); every algorithm lives in its own folder
`algorithms/<category>/<algorithm>/` (74 algorithms in 15 categories).

## Layout
```
dsa/python/
├── Makefile                 test-unit / test-integration / test-regression / test / run-all
├── pyproject.toml           pytest config: pythonpath ".", markers, --strict-markers
├── requirements-dev.txt     pytest
├── datastructures/
│   ├── array/               DynamicArray
│   ├── linkedlist/          LinkedList, CircularLinkedList, DoublyLinkedList
│   ├── stack/               Stack
│   ├── queue/               Queue, Deque
│   ├── binarysearchtree/    BinarySearchTree
│   ├── hashtable/           ChainingHashTable, LinearProbingHashTable
│   ├── heap/                MaxHeap, MinHeap, PriorityQueue
│   ├── binarytree/          BinaryTree
│   ├── balancedtree/        AVLTree, RedBlackTree
│   ├── trie/                Trie
│   ├── graph/               AdjacencyListGraph, AdjacencyMatrixGraph
│   ├── disjointset/         DisjointSet
│   ├── rangequery/          FenwickTree, SegmentTree
│   ├── string/              StringBuilder; reverse_words, is_anagram, rle_encode/decode, ...
│   └── matrix/              Matrix
├── algorithms/
│   ├── graphutil/           support code (not a lesson): plain graph inputs -> adjacency lists
│   ├── sorting/             bubblesort, selectionsort, insertionsort, mergesort, quicksort,
│   │                        heapsort, countingsort, radixsort, bucketsort, shellsort, timsort
│   ├── searching/           linearsearch, binarysearch, jumpsearch, interpolationsearch,
│   │                        exponentialsearch, ternarysearch, binarysearchonanswer
│   ├── graphtraversal/      bfs, dfs, cycledetection, connectedcomponents, bipartitecheck
│   ├── shortestpath/        dijkstra, bellmanford, floydwarshall, astar
│   ├── minimumspanningtree/ kruskal, prim
│   ├── graphordering/       topologicalsortkahn, topologicalsortdfs, kosaraju, tarjan
│   ├── dynamicprogramming/  fibonacci, knapsack, longestcommonsubsequence,
│   │                        longestincreasingsubsequence, editdistance, coinchange,
│   │                        matrixchainmultiplication
│   ├── greedy/              activityselection, fractionalknapsack, huffmancoding, jobsequencing
│   ├── backtracking/        nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/    mergesort, quickselect, closestpair, strassen
│   ├── twopointers/         pairsum, removeduplicates, containerwithmostwater, threesum,
│   │                        validpalindrome
│   ├── slidingwindow/       maxsumsubarray, longestsubstringwithoutrepeats,
│   │                        minimumwindowsubstring
│   ├── stringmatching/      naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/     countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── conftest.py          enforces one suite marker per test, matching its suite folder
    ├── support.py           shared helpers: fixture loader, op-script replayer, sort inputs
    ├── support_datastructures.py  helpers for the newer data-structure fixtures (keys, KeyError)
    ├── support_more.py      helpers for the "more algorithms" fixtures (expect, case_id)
    ├── unit/
    │   ├── test_main_programs.py  runs every lesson's main() demo
    │   ├── datastructures/  test_<module>.py, one file per data-structure module
    │   └── algorithms/      <category>/test_<algorithm>.py, one file per algorithm
    ├── integration/         test_<area>_<scenario>.py, one file per scenario
    └── regression/          test_fixtures_<area>_<file>[_<lesson>].py (fixture replays)
                             + test_named_bugs_<area>[_...].py, core_*.py helpers
```

Every lesson folder is a package whose `__init__.py` re-exports its public
names, so you write `from datastructures.queue import Queue` or
`from algorithms.sorting.mergesort import merge_sort`. A variant in a topic
folder is imported from its own module, e.g.
`from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList` or
`from datastructures.heap.priority_queue import PriorityQueue`. Category packages
(`algorithms/sorting/__init__.py`, ...) and the two top-level packages import
**nothing**, so adding a folder never requires editing a parent file.

## Prerequisites

* Python 3.11 or newer (CI uses 3.12; developed on 3.13). No third-party runtime dependencies.
* pytest: `python3 -m pip install -r requirements-dev.txt`
* GNU make (or run the pytest commands below directly).

## Running the lessons

Every lesson can be run on its own. Its primary module (the first file named in the
lesson's README, e.g. `binary_heap.py` for the heap folder) ends with a `main()` that
builds a small example, shows the main operations, an edge case and an error path,
and prints one line per step. The variants in the same folder (doubly linked list,
deque, max-heap, ...) are shown by that same `main()`. Run one lesson from this folder
with `python3 -m` and the module's dotted path:

```bash
cd dsa/python
python3 -m datastructures.array.dynamic_array
python3 -m algorithms.sorting.mergesort.merge_sort
```

The output looks like this:

```
== Dynamic array ==
new array -> [] (size 0, capacity 4)
push 10, 20, 30, 40, 50 -> [10, 20, 30, 40, 50] (size 5, capacity 8)
...
get(99) -> error: index 99 out of range [0, 6)
```

Run every demo, stopping at the first failure:

```bash
make run-all
```

`python3 -m` (rather than `python3 path/to/file.py`) is needed because the lessons use
absolute imports such as `from datastructures.queue import Queue`, which only resolve
with this folder on the import path. Python may print `RuntimeWarning: '...' found in
sys.modules after import of package ...` first: the lesson package's `__init__.py`
re-exports the module's classes, so the module is already imported when `-m` runs it
again as `__main__`. It is harmless; `make run-all` hides it with
`-W ignore::RuntimeWarning:runpy`, and you can pass the same flag yourself.
The unit test `tests/unit/test_main_programs.py` runs every demo and checks that each
lesson folder has exactly one.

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

* **Unit**: one file per data-structure module (`tests/unit/datastructures/test_<module>.py`, e.g.
  `test_doubly_linked_list.py`) and one per algorithm module
  (`tests/unit/algorithms/<category>/test_<module>.py`), plus
  `tests/unit/algorithms/graphutil/test_adjacency.py` for the graph support code and
  `tests/unit/test_main_programs.py`, which runs every lesson's `main()` demo.
* **Integration** (one file per scenario, named after its area, 24 files), for example:
  * every sort agrees with `sorted()` and works with `binary_search` / `lower_bound`; jump,
    interpolation and exponential search agree with binary search;
  * BST in-order equals `merge_sort` and `remove_duplicates`; AVL and red-black trees match the BST;
  * BFS, DFS and Dijkstra reach the same vertex set; Bellman-Ford, Dijkstra and Floyd-Warshall
    agree; Kruskal and Prim find the same total weight; both topological sorts are valid;
    Kosaraju and Tarjan find the same components; disjoint set matches graph components;
  * hash tables vs `dict`, heap drain vs heap sort, range queries and DP/greedy answers vs
    brute force, trie autocomplete vs a sorted word list, quickselect vs sorting, Strassen and
    matrix chain vs naive multiplication, the four string searches agree, backtracking subsets
    vs bitmask subsets; stack + queue; linked list → dynamic array → merge sort.
* **Regression**: every case in `../fixtures/regression/datastructures/*.json` and
  `../fixtures/regression/algorithms/*.json`: at least one `test_fixtures_<area>_<file>[_<lesson>].py`
  per fixture file (the graph lessons replay `graphtraversal.json`, `shortestpath.json`,
  `minimumspanningtree.json` and `graphordering.json`), and named bug guards in
  `test_named_bugs_<area>[_<category>_<algorithm>].py`, e.g.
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
| Demo | a `main()` (docstring) at the end of that module, followed by `if __name__ == "__main__":` / `main()`, that prints the lesson's steps, one edge case and one caught error; `make run-all` and `tests/unit/test_main_programs.py` find it by the guard |
| Package | `algorithms/<category>/<algorithm>/__init__.py` re-exporting the public names (`__all__`) |
| README | `algorithms/<category>/<algorithm>/README.md`: what it is, how it works step by step, complexity, when to use it, usage snippet, common mistakes, and a "How to run" section with the `python3 -m` command (before "Related lessons" if there is one) |
| Category index | a row in `algorithms/<category>/README.md` linking the folder |
| Unit test | `tests/unit/algorithms/<category>/test_<snake_name>.py` (the package `__init__.py` already exists for all 15 categories) |
| Integration test | `tests/integration/test_<area>_<scenario>.py`, one file per scenario, e.g. `test_algorithms_shortestpath_bellmanford_dijkstra.py` |
| Fixture test | `tests/regression/test_fixtures_algorithms_<category>.py` for a new fixture file; for a new sort on the existing `sorting.json`, add `test_fixtures_algorithms_sorting_<algorithm>.py` |
| Named bug test | `tests/regression/test_named_bugs_algorithms_<category>_<algorithm>.py` |

A data structure `<topic>` follows the same pattern: code and README in
`datastructures/<topic>/` (variants are separate files in the same folder; give the
primary module the `main()` demo and let it show the variants too), unit
tests in `tests/unit/datastructures/test_<snake_name>.py`, fixture replay in
`tests/regression/test_fixtures_datastructures_<topic>.py`, named bugs in
`tests/regression/test_named_bugs_datastructures_<topic>.py`.

Every test file starts with `pytestmark = pytest.mark.<suite>` matching its folder.

Helpers to call (all read-only):

* `tests/support.py`: `load_fixture("algorithms/<category>.json")` or
  `load_fixture("datastructures/<topic>.json")`;
  `op_script_cases("datastructures/<topic>.json", key="cases")` → `pytest.param` per case, for
  `@pytest.mark.parametrize("case", ...)`, then `run_op_script(obj, case["ops"], case["expected"], case["name"])`;
  `assert_same(actual, expected, context)` for JSON-strict comparison; `SORT_EDGE_CASES` and
  `random_int_lists(seed)` for sorting unit tests
* `tests/support_datastructures.py`: `replay_ds_script` (also accepts `KeyError` as `"error"`),
  `function_cases(path, key)` + `check_function_case` for function-style fixtures
  (`string.json`, `matrix.json`)
* `tests/support_more.py`: `expect(call, expected, context)` and `case_id` for the DP, greedy,
  backtracking, ... fixtures
* `tests/regression/core_*.py`: shared case selection for the sorting, searching and graph fixtures
* graph lessons: `from algorithms.graphutil import build_adjacency, check_vertex, check_vertex_count`

Files that must **not** need editing when a lesson is added: `algorithms/__init__.py`,
`datastructures/__init__.py`, every `algorithms/<category>/__init__.py`, everything in
`algorithms/graphutil/`, `tests/conftest.py`, the `tests/support*.py` and
`tests/regression/core_*.py` helpers, every test package `__init__.py`, the existing
`tests/regression/test_fixtures_*.py` and `test_named_bugs_*.py` files, `Makefile` and
`pyproject.toml`.

## Lessons
| Area | Lesson | Folder | Main API |
|---|---|---|---|
| Data structures | Dynamic array | [datastructures/array](datastructures/array/README.md) | `DynamicArray` |
| Data structures | Linked lists | [datastructures/linkedlist](datastructures/linkedlist/README.md) | `LinkedList`, `CircularLinkedList`, `DoublyLinkedList` |
| Data structures | Stack | [datastructures/stack](datastructures/stack/README.md) | `Stack` |
| Data structures | Queue and deque | [datastructures/queue](datastructures/queue/README.md) | `Queue`, `Deque` |
| Data structures | Binary search tree | [datastructures/binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree` |
| Data structures | Hash tables | [datastructures/hashtable](datastructures/hashtable/README.md) | `ChainingHashTable`, `LinearProbingHashTable` |
| Data structures | Heaps and priority queue | [datastructures/heap](datastructures/heap/README.md) | `MaxHeap`, `MinHeap`, `PriorityQueue` |
| Data structures | Binary tree | [datastructures/binarytree](datastructures/binarytree/README.md) | `BinaryTree` |
| Data structures | Balanced trees | [datastructures/balancedtree](datastructures/balancedtree/README.md) | `AVLTree`, `RedBlackTree` |
| Data structures | Trie | [datastructures/trie](datastructures/trie/README.md) | `Trie` |
| Data structures | Graph | [datastructures/graph](datastructures/graph/README.md) | `AdjacencyListGraph`, `AdjacencyMatrixGraph` |
| Data structures | Disjoint set (union-find) | [datastructures/disjointset](datastructures/disjointset/README.md) | `DisjointSet` |
| Data structures | Range queries | [datastructures/rangequery](datastructures/rangequery/README.md) | `FenwickTree`, `SegmentTree` |
| Data structures | Strings | [datastructures/string](datastructures/string/README.md) | `StringBuilder`, `is_anagram`, `longest_common_prefix`, `reverse_words`, `rle_decode`, `rle_encode` |
| Data structures | Matrix | [datastructures/matrix](datastructures/matrix/README.md) | `Matrix` |
| Sorting | Bubble sort | [algorithms/sorting/bubblesort](algorithms/sorting/bubblesort/README.md) | `bubble_sort` |
| Sorting | Selection sort | [algorithms/sorting/selectionsort](algorithms/sorting/selectionsort/README.md) | `selection_sort` |
| Sorting | Insertion sort | [algorithms/sorting/insertionsort](algorithms/sorting/insertionsort/README.md) | `insertion_sort` |
| Sorting | Merge sort | [algorithms/sorting/mergesort](algorithms/sorting/mergesort/README.md) | `merge_sort` |
| Sorting | Quick sort | [algorithms/sorting/quicksort](algorithms/sorting/quicksort/README.md) | `quick_sort` |
| Sorting | Heap sort | [algorithms/sorting/heapsort](algorithms/sorting/heapsort/README.md) | `heap_sort` |
| Sorting | Counting sort | [algorithms/sorting/countingsort](algorithms/sorting/countingsort/README.md) | `counting_sort` |
| Sorting | Radix sort | [algorithms/sorting/radixsort](algorithms/sorting/radixsort/README.md) | `radix_sort` |
| Sorting | Bucket sort | [algorithms/sorting/bucketsort](algorithms/sorting/bucketsort/README.md) | `bucket_sort` |
| Sorting | Shell sort | [algorithms/sorting/shellsort](algorithms/sorting/shellsort/README.md) | `shell_sort` |
| Sorting | Timsort | [algorithms/sorting/timsort](algorithms/sorting/timsort/README.md) | `tim_sort` |
| Searching | Linear search | [algorithms/searching/linearsearch](algorithms/searching/linearsearch/README.md) | `linear_search` |
| Searching | Binary search | [algorithms/searching/binarysearch](algorithms/searching/binarysearch/README.md) | `binary_search`, `lower_bound`, `search_rotated` |
| Searching | Jump search | [algorithms/searching/jumpsearch](algorithms/searching/jumpsearch/README.md) | `jump_search` |
| Searching | Interpolation search | [algorithms/searching/interpolationsearch](algorithms/searching/interpolationsearch/README.md) | `interpolation_search` |
| Searching | Exponential search | [algorithms/searching/exponentialsearch](algorithms/searching/exponentialsearch/README.md) | `exponential_search` |
| Searching | Ternary search | [algorithms/searching/ternarysearch](algorithms/searching/ternarysearch/README.md) | `ternary_search` |
| Searching | Binary search on the answer | [algorithms/searching/binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | `integer_sqrt`, `min_eating_speed`, `ship_within_days` |
| Graph traversal | Breadth-first search | [algorithms/graphtraversal/bfs](algorithms/graphtraversal/bfs/README.md) | `bfs` |
| Graph traversal | Depth-first search | [algorithms/graphtraversal/dfs](algorithms/graphtraversal/dfs/README.md) | `dfs` |
| Graph traversal | Cycle detection | [algorithms/graphtraversal/cycledetection](algorithms/graphtraversal/cycledetection/README.md) | `has_cycle` |
| Graph traversal | Connected components | [algorithms/graphtraversal/connectedcomponents](algorithms/graphtraversal/connectedcomponents/README.md) | `connected_components` |
| Graph traversal | Bipartite check | [algorithms/graphtraversal/bipartitecheck](algorithms/graphtraversal/bipartitecheck/README.md) | `bipartite_coloring`, `is_bipartite` |
| Shortest path | Dijkstra | [algorithms/shortestpath/dijkstra](algorithms/shortestpath/dijkstra/README.md) | `dijkstra` |
| Shortest path | Bellman-Ford | [algorithms/shortestpath/bellmanford](algorithms/shortestpath/bellmanford/README.md) | `bellman_ford` |
| Shortest path | Floyd-Warshall | [algorithms/shortestpath/floydwarshall](algorithms/shortestpath/floydwarshall/README.md) | `floyd_warshall` |
| Shortest path | A* | [algorithms/shortestpath/astar](algorithms/shortestpath/astar/README.md) | `astar_grid` |
| Minimum spanning tree | Kruskal | [algorithms/minimumspanningtree/kruskal](algorithms/minimumspanningtree/kruskal/README.md) | `kruskal` |
| Minimum spanning tree | Prim | [algorithms/minimumspanningtree/prim](algorithms/minimumspanningtree/prim/README.md) | `prim` |
| Graph ordering | Topological sort (Kahn) | [algorithms/graphordering/topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | `topological_sort_kahn` |
| Graph ordering | Topological sort (DFS) | [algorithms/graphordering/topologicalsortdfs](algorithms/graphordering/topologicalsortdfs/README.md) | `topological_sort_dfs` |
| Graph ordering | Kosaraju (SCC) | [algorithms/graphordering/kosaraju](algorithms/graphordering/kosaraju/README.md) | `kosaraju` |
| Graph ordering | Tarjan (SCC) | [algorithms/graphordering/tarjan](algorithms/graphordering/tarjan/README.md) | `tarjan` |
| Dynamic programming | Fibonacci | [algorithms/dynamicprogramming/fibonacci](algorithms/dynamicprogramming/fibonacci/README.md) | `fibonacci`, `fibonacci_bottom_up`, `fibonacci_memo` |
| Dynamic programming | 0/1 knapsack | [algorithms/dynamicprogramming/knapsack](algorithms/dynamicprogramming/knapsack/README.md) | `knapsack` |
| Dynamic programming | Longest common subsequence | [algorithms/dynamicprogramming/longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md) | `lcs` |
| Dynamic programming | Longest increasing subsequence | [algorithms/dynamicprogramming/longestincreasingsubsequence](algorithms/dynamicprogramming/longestincreasingsubsequence/README.md) | `lis_length`, `lis_sequence` |
| Dynamic programming | Edit distance | [algorithms/dynamicprogramming/editdistance](algorithms/dynamicprogramming/editdistance/README.md) | `edit_distance` |
| Dynamic programming | Coin change | [algorithms/dynamicprogramming/coinchange](algorithms/dynamicprogramming/coinchange/README.md) | `coin_change` |
| Dynamic programming | Matrix chain multiplication | [algorithms/dynamicprogramming/matrixchainmultiplication](algorithms/dynamicprogramming/matrixchainmultiplication/README.md) | `matrix_chain` |
| Greedy | Activity selection | [algorithms/greedy/activityselection](algorithms/greedy/activityselection/README.md) | `activity_selection` |
| Greedy | Fractional knapsack | [algorithms/greedy/fractionalknapsack](algorithms/greedy/fractionalknapsack/README.md) | `fractional_knapsack` |
| Greedy | Huffman coding | [algorithms/greedy/huffmancoding](algorithms/greedy/huffmancoding/README.md) | `huffman_codes`, `huffman_total_bits` |
| Greedy | Job sequencing | [algorithms/greedy/jobsequencing](algorithms/greedy/jobsequencing/README.md) | `job_sequencing` |
| Backtracking | N-queens | [algorithms/backtracking/nqueens](algorithms/backtracking/nqueens/README.md) | `n_queens_count`, `n_queens_solutions` |
| Backtracking | Sudoku solver | [algorithms/backtracking/sudokusolver](algorithms/backtracking/sudokusolver/README.md) | `sudoku_solve` |
| Backtracking | Permutations | [algorithms/backtracking/permutations](algorithms/backtracking/permutations/README.md) | `permutations` |
| Backtracking | Subsets | [algorithms/backtracking/subsets](algorithms/backtracking/subsets/README.md) | `subsets` |
| Backtracking | Rat in a maze | [algorithms/backtracking/ratinamaze](algorithms/backtracking/ratinamaze/README.md) | `rat_in_maze` |
| Divide and conquer | Merge sort (inversion counting) | [algorithms/divideandconquer/mergesort](algorithms/divideandconquer/mergesort/README.md) | `merge_sort_count_inversions` |
| Divide and conquer | Quickselect | [algorithms/divideandconquer/quickselect](algorithms/divideandconquer/quickselect/README.md) | `quickselect` |
| Divide and conquer | Closest pair of points | [algorithms/divideandconquer/closestpair](algorithms/divideandconquer/closestpair/README.md) | `closest_pair` |
| Divide and conquer | Strassen multiplication | [algorithms/divideandconquer/strassen](algorithms/divideandconquer/strassen/README.md) | `strassen` |
| Two pointers | Pair sum | [algorithms/twopointers/pairsum](algorithms/twopointers/pairsum/README.md) | `pair_sum` |
| Two pointers | Remove duplicates | [algorithms/twopointers/removeduplicates](algorithms/twopointers/removeduplicates/README.md) | `remove_duplicates` |
| Two pointers | Container with most water | [algorithms/twopointers/containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | `max_area` |
| Two pointers | Three sum | [algorithms/twopointers/threesum](algorithms/twopointers/threesum/README.md) | `three_sum` |
| Two pointers | Valid palindrome | [algorithms/twopointers/validpalindrome](algorithms/twopointers/validpalindrome/README.md) | `is_palindrome` |
| Sliding window | Max sum subarray of size k | [algorithms/slidingwindow/maxsumsubarray](algorithms/slidingwindow/maxsumsubarray/README.md) | `max_sum_subarray` |
| Sliding window | Longest substring without repeats | [algorithms/slidingwindow/longestsubstringwithoutrepeats](algorithms/slidingwindow/longestsubstringwithoutrepeats/README.md) | `longest_substring_without_repeats` |
| Sliding window | Minimum window substring | [algorithms/slidingwindow/minimumwindowsubstring](algorithms/slidingwindow/minimumwindowsubstring/README.md) | `minimum_window_substring` |
| String matching | Naive search | [algorithms/stringmatching/naive](algorithms/stringmatching/naive/README.md) | `naive_search` |
| String matching | Knuth-Morris-Pratt | [algorithms/stringmatching/kmp](algorithms/stringmatching/kmp/README.md) | `kmp_search`, `prefix_function` |
| String matching | Rabin-Karp | [algorithms/stringmatching/rabinkarp](algorithms/stringmatching/rabinkarp/README.md) | `rabin_karp_hash`, `rabin_karp_search` |
| String matching | Z-algorithm | [algorithms/stringmatching/zalgorithm](algorithms/stringmatching/zalgorithm/README.md) | `z_array`, `z_search` |
| String matching | Manacher | [algorithms/stringmatching/manacher](algorithms/stringmatching/manacher/README.md) | `manacher` |
| Bit manipulation | Count set bits | [algorithms/bitmanipulation/countsetbits](algorithms/bitmanipulation/countsetbits/README.md) | `count_set_bits` |
| Bit manipulation | Power of two | [algorithms/bitmanipulation/poweroftwo](algorithms/bitmanipulation/poweroftwo/README.md) | `is_power_of_two` |
| Bit manipulation | Single number | [algorithms/bitmanipulation/singlenumber](algorithms/bitmanipulation/singlenumber/README.md) | `single_number` |
| Bit manipulation | Bitmask subsets | [algorithms/bitmanipulation/bitmasksubsets](algorithms/bitmanipulation/bitmasksubsets/README.md) | `bitmask_subsets` |
| Math | GCD and LCM | [algorithms/math/gcdlcm](algorithms/math/gcdlcm/README.md) | `gcd`, `lcm` |
| Math | Sieve of Eratosthenes | [algorithms/math/sieve](algorithms/math/sieve/README.md) | `sieve` |
| Math | Fast power | [algorithms/math/fastpower](algorithms/math/fastpower/README.md) | `fast_power` |
| Math | Modular inverse | [algorithms/math/modularinverse](algorithms/math/modularinverse/README.md) | `mod_inverse` |

Category indexes: [sorting](algorithms/sorting/README.md), [searching](algorithms/searching/README.md), [graphtraversal](algorithms/graphtraversal/README.md), [shortestpath](algorithms/shortestpath/README.md), [minimumspanningtree](algorithms/minimumspanningtree/README.md), [graphordering](algorithms/graphordering/README.md), [dynamicprogramming](algorithms/dynamicprogramming/README.md), [greedy](algorithms/greedy/README.md), [backtracking](algorithms/backtracking/README.md), [divideandconquer](algorithms/divideandconquer/README.md), [twopointers](algorithms/twopointers/README.md), [slidingwindow](algorithms/slidingwindow/README.md), [stringmatching](algorithms/stringmatching/README.md), [bitmanipulation](algorithms/bitmanipulation/README.md), [math](algorithms/math/README.md); support code: [graphutil](algorithms/graphutil/README.md).
