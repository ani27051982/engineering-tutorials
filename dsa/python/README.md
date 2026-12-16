# Data structures and algorithms in Python

Ten lessons, each a small, fully typed, documented module with its own README,
and three test suites (unit, integration, regression). The same lessons exist in
Java, Node.js, Go, Rust and R under `../<language>/` with identical folder names,
so you can compare one idea across languages. The repo-wide rules are in
[`../../CONTRIBUTING.md`](../../CONTRIBUTING.md).

## Layout

```
dsa/python/
├── Makefile                 test-unit / test-integration / test-regression / test
├── pyproject.toml           pytest config: pythonpath ".", markers, --strict-markers
├── requirements-dev.txt     pytest
├── datastructures/
│   ├── array/               DynamicArray       (dynamic_array.py)
│   ├── linkedlist/          LinkedList         (linked_list.py)
│   ├── stack/               Stack              (stack.py)
│   ├── queue/               Queue              (circular_queue.py)
│   └── binarysearchtree/    BinarySearchTree   (binary_search_tree.py)
├── algorithms/
│   ├── sorting/             insertion, merge, quick, heap, counting sort
│   ├── searching/           linear, binary, lower_bound, rotated, integer_sqrt
│   ├── graph/               Graph: bfs, dfs, dijkstra, topological_sort
│   ├── dynamicprogramming/  fibonacci (memo + bottom-up), coin_change, lcs, knapsack
│   └── twopointers/         pair_sum, remove_duplicates, is_palindrome, max_area
└── tests/
    ├── conftest.py          enforces one suite marker per test, matching its folder
    ├── support.py           fixture loader + operation-script replayer
    ├── unit/                one file per topic            (marker: unit)
    ├── integration/         topics used together          (marker: integration)
    └── regression/          shared JSON fixtures + named bug tests (marker: regression)
```

Every topic folder is a package: `__init__.py` re-exports the public names, so
you write `from datastructures.queue import Queue`.

## Prerequisites

* Python 3.11 or newer (CI uses 3.12; developed on 3.13). No third-party runtime dependencies.
* pytest: `python3 -m pip install -r requirements-dev.txt`
* GNU make (or run the pytest commands below directly).

## Running the tests

Run from this folder:

| Command | Runs | Same as |
|---|---|---|
| `make test-unit` | each topic in isolation, edge cases and errors | `python3 -m pytest -m unit` |
| `make test-integration` | several topics together | `python3 -m pytest -m integration` |
| `make test-regression` | the 10 shared fixture files + named bug tests | `python3 -m pytest -m regression` |
| `make test` | everything | `python3 -m pytest` |

Useful extras: `python3 -m pytest tests/unit/test_queue.py -v` (one file),
`python3 -m pytest -k dijkstra` (by name), `make clean` (remove caches).

What each suite covers:

* **Unit**: one test file per topic (`tests/unit/test_<topic>.py`).
* **Integration** (the six required cross-topic checks):
  * (1) every sort's output works with `binary_search` and `lower_bound`: `test_sorting_with_searching.py`;
  * (2) BST in-order equals `merge_sort` of the distinct values and (6) `remove_duplicates(merge_sort(xs))`
    equals BST in-order: `test_tree_and_sorting.py`;
  * (3) BFS, DFS and Dijkstra reach the same vertex set: `test_graph_traversals.py`;
  * (4) reverse a queue with the stack; linked list → dynamic array → merge sort round trip:
    `test_containers_round_trip.py`;
  * (5) coin change, knapsack and LCS against brute force on seeded random inputs: `test_dp_brute_force.py`.
* **Regression**: every case in `../fixtures/regression/*.json` (`test_fixtures_datastructures.py`,
  `test_fixtures_algorithms.py`) and named bug guards in `test_named_bugs.py`, e.g.
  `test_quick_sort_on_10000_sorted_elements_does_not_hit_recursion_limit` and
  `test_queue_wrap_then_grow_keeps_fifo_order`.

## Python-specific notes

* **Suites are selected by marker.** Each test file sets `pytestmark = pytest.mark.unit`
  (or `integration` / `regression`). `--strict-markers` rejects typos, and
  `tests/conftest.py` fails the run if a test has no suite marker, two markers, or a
  marker that does not match its folder, so no test can silently fall out of `make test-unit`.
* **Fixtures** are read from `../fixtures/regression/<name>.json` relative to this
  folder. Operation names in the JSON are already snake_case, so the replayer calls
  `getattr(obj, op)(*args)` directly. `"error"` means the call must raise
  `IndexError` (bad index, empty container) or `ValueError` (min/max of an empty tree).
  Results are compared strictly: `True` is not accepted where `1` is expected.
* **Recursion limit.** CPython stops at about 1000 nested calls. The BST, graph DFS
  and merge sort are therefore written with loops and explicit stacks, and quick sort
  recurses only into the smaller partition. Named regression tests use inputs deeper
  than the limit to prove it.
* **Errors** follow the built-ins: `IndexError` for positions and empty containers
  (like `list.pop()`), `ValueError` for bad arguments and empty `min`/`max`.
* **Types**: every public function and class is annotated; containers are `Generic[T]`.
  The library type-checks with `mypy --strict`.
* **Teaching vs production**: these classes show *how* things work. In real code use
  `list`, `collections.deque`, `heapq`, `bisect` and `sorted()`.

## Topics

| Area | Topic | Folder | Main API |
|---|---|---|---|
| Data structures | Dynamic array | [datastructures/array](datastructures/array/README.md) | `DynamicArray` |
| Data structures | Singly linked list | [datastructures/linkedlist](datastructures/linkedlist/README.md) | `LinkedList` |
| Data structures | Stack | [datastructures/stack](datastructures/stack/README.md) | `Stack` |
| Data structures | Queue (circular buffer) | [datastructures/queue](datastructures/queue/README.md) | `Queue` |
| Data structures | Binary search tree | [datastructures/binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree` |
| Algorithms | Sorting | [algorithms/sorting](algorithms/sorting/README.md) | `insertion_sort`, `merge_sort`, `quick_sort`, `heap_sort`, `counting_sort` |
| Algorithms | Searching | [algorithms/searching](algorithms/searching/README.md) | `linear_search`, `binary_search`, `lower_bound`, `search_rotated`, `integer_sqrt` |
| Algorithms | Graph | [algorithms/graph](algorithms/graph/README.md) | `Graph.bfs`, `dfs`, `dijkstra`, `topological_sort` |
| Algorithms | Dynamic programming | [algorithms/dynamicprogramming](algorithms/dynamicprogramming/README.md) | `fibonacci`, `coin_change`, `lcs`, `knapsack` |
| Algorithms | Two pointers | [algorithms/twopointers](algorithms/twopointers/README.md) | `pair_sum`, `remove_duplicates`, `is_palindrome`, `max_area` |
