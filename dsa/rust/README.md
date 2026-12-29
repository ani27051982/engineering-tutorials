# Data structures and algorithms in Rust

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/rust--dsa-rust.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/rust.yml)

The Rust edition of the DSA tutorials. Every data structure has its own folder under
`datastructures/`, and every algorithm has its own folder under `algorithms/<category>/`, each with
a `mod.rs` (code + unit tests), a `README.md` (the lesson) and a `demo.rs` (a runnable `main` that
prints the lesson at work). The same folder names and shared
fixtures exist for Java, Python, Node.js, Go and R (see `../../CONTRIBUTING.md`).

## Layout

```
dsa/rust/
├── Cargo.toml            crate `dsa`, edition 2021, lib at lib.rs, serde_json as dev-dependency only,
│                         one [[example]] per lesson demo
├── Cargo.lock
├── Makefile              test-unit, test-integration, test-regression, test (+ test-doc, lint, fmt,
│                         run, run-all)
├── build.rs              declares every test file of tests/integration and tests/regression
├── lib.rs                crate root: `pub mod algorithms; pub mod datastructures; pub mod error;`
├── error.rs              DsaError, the one error type shared by every lesson
├── datastructures/
│   ├── mod.rs            declares all 15 topics
│   ├── array/            DynamicArray
│   ├── linkedlist/       LinkedList (mod.rs), DoublyLinkedList (doubly.rs), CircularLinkedList (circular.rs)
│   ├── stack/            Stack
│   ├── queue/            Queue (mod.rs), Deque (deque.rs)
│   ├── binarysearchtree/ BinarySearchTree
│   ├── hashtable/        ChainingHashTable (chaining.rs), LinearProbingHashTable (linearprobing.rs)
│   ├── heap/             MinHeap, MaxHeap (mod.rs), PriorityQueue (priorityqueue.rs)
│   ├── binarytree/       BinaryTree
│   ├── balancedtree/     AvlTree (avl.rs), RedBlackTree (redblack.rs)
│   ├── trie/             Trie
│   ├── graph/            Graph trait, AdjacencyListGraph, AdjacencyMatrixGraph
│   ├── disjointset/      DisjointSet
│   ├── rangequery/       FenwickTree (fenwicktree.rs), SegmentTree (segmenttree.rs)
│   ├── string/           functions (mod.rs), StringBuilder (builder.rs)
│   └── matrix/           Matrix
├── algorithms/
│   ├── mod.rs            declares all 15 categories + graphutil
│   ├── graphutil/        support code: (n, edges, directed) -> adjacency lists
│   ├── sorting/          bubblesort/ selectionsort/ insertionsort/ mergesort/ quicksort/ heapsort/
│   │                     countingsort/ radixsort/ bucketsort/ shellsort/ timsort/
│   │                     (+ testsupport.rs)
│   ├── searching/        linearsearch/ binarysearch/ jumpsearch/ interpolationsearch/
│   │                     exponentialsearch/ ternarysearch/ binarysearchonanswer/
│   ├── graphtraversal/   bfs/ dfs/ cycledetection/ connectedcomponents/ bipartitecheck/
│   ├── shortestpath/     dijkstra/ bellmanford/ floydwarshall/ astar/
│   ├── minimumspanningtree/ kruskal/ prim/
│   ├── graphordering/    topologicalsortkahn/ topologicalsortdfs/ kosaraju/ tarjan/
│   ├── dynamicprogramming/ fibonacci/ knapsack/ longestcommonsubsequence/
│   │                       longestincreasingsubsequence/ editdistance/ coinchange/
│   │                       matrixchainmultiplication/
│   ├── greedy/           activityselection/ fractionalknapsack/ huffmancoding/ jobsequencing/
│   ├── backtracking/     nqueens/ sudokusolver/ permutations/ subsets/ ratinamaze/
│   ├── divideandconquer/ mergesort/ quickselect/ closestpair/ strassen/
│   ├── twopointers/      pairsum/ removeduplicates/ containerwithmostwater/ threesum/
│   │                     validpalindrome/
│   ├── slidingwindow/    maxsumsubarray/ longestsubstringwithoutrepeats/ minimumwindowsubstring/
│   ├── stringmatching/   naive/ kmp/ rabinkarp/ zalgorithm/ manacher/
│   ├── bitmanipulation/  countsetbits/ poweroftwo/ singlenumber/ bitmasksubsets/
│   └── math/             gcdlcm/ sieve/ fastpower/ modularinverse/
└── tests/
    ├── integration/      main.rs, support.rs (SplitMix64), one <area>_<scenario>.rs per scenario
    └── regression/       main.rs, support.rs (fixture loader, op-script replayer),
                          core_regression_helpers.rs, datastructures_ds_replay.rs (extra helpers),
                          <area>_<name>[_...]_fixture.rs per fixture file, *_named_bugs.rs
```

Each category folder has a `README.md` that indexes its algorithms with a one-line summary and
the complexity; a data-structure variant (deque, doubly linked list, ...) is a submodule file in
its topic folder, e.g. `dsa::datastructures::queue::deque::Deque`. Unit tests are not under `tests/`: see the notes below.

## Prerequisites

* Rust stable (developed with 1.97; the crate declares `rust-version = "1.82"`).
* Network access on the first build, to download `serde_json` (used only by the tests).
* Optional: `clippy` and `rustfmt` components for `make lint` and `make fmt`.

## Running the lessons

Every lesson folder has a `demo.rs` with a `fn main` that builds the lesson's object or calls its
algorithm on a small input and prints one line per step, including an edge case and an error path.
Rust can't put `main` inside a library file such as `mod.rs`, so each demo is a separate example
crate, registered in `Cargo.toml` as an `[[example]]` and using the library like any other caller
(`use dsa::...`). Example names: a data structure uses its topic (`array`, `linkedlist`), an
algorithm uses `<category>_<algorithm>` (`sorting_mergesort`, `shortestpath_dijkstra`).

Run one lesson, from this folder:

```bash
cd dsa/rust
cargo run --example array               # or: make run EXAMPLE=array
cargo run --example sorting_mergesort   # or: make run EXAMPLE=sorting_mergesort
```

Run every demo (builds the examples once, prints `==> <name>` before each, stops at the first
failure):

```bash
make run-all
```

`cargo build --examples` compiles them all; `make lint` lints them with the rest of the crate.

## Running the tests

| Command | Runs | Cargo command |
|---|---|---|
| `make test-unit` | `#[cfg(test)] mod tests` inside every module | `cargo test --lib` |
| `make test-integration` | `tests/integration/main.rs` | `cargo test --test integration` |
| `make test-regression` | `tests/regression/main.rs` | `cargo test --test regression` |
| `make test` | all three | |
| `make test-doc` | the examples in the doc comments | `cargo test --doc` |
| `make lint` | clippy, warnings as errors (examples included) | `cargo clippy --all-targets -- -D warnings` |
| `make run EXAMPLE=<name>` | one lesson's demo | `cargo run --example <name>` |
| `make run-all` | every lesson's demo | `cargo build --examples`, then `cargo run --example` each |

Run one lesson's tests with a filter, for example `cargo test --lib sorting::quicksort`,
`cargo test --test integration algorithms_sorting` or `cargo test --test regression dijkstra`.
`cargo doc --no-deps --open` renders all the doc comments as a browsable book.

## Rust-specific notes

* **One module per folder.** `algorithms/sorting/mergesort/mod.rs` is the module
  `dsa::algorithms::sorting::mergesort`; import functions by their full path
  (`use dsa::algorithms::sorting::mergesort::merge_sort;`). Category modules do not re-export.
* **Unit tests live inside the code** (`#[cfg(test)] mod tests` at the bottom of each `mod.rs`).
  That is the Rust idiom: the test module can see private items (for example the linked list's
  arena) and is compiled only for `cargo test`. Integration and regression tests sit in `tests/`
  and, like real users, see only the public API.
* **`tests/<suite>/main.rs` + `build.rs`**: each suite is one test binary made of many files. Rust
  compiles only files declared with `mod`, so `build.rs` lists every `.rs` file in
  `tests/integration/` and `tests/regression/` (except `main.rs` and `support.rs`) and `main.rs`
  `include!`s that list. Adding a test file therefore needs no edit anywhere else, and cargo
  re-runs the script when a file is added. Test file names must be snake_case identifiers.
* **The library lives at the folder root** (`[lib] path = "lib.rs"`) instead of `src/`, so
  `dsa/rust/datastructures/array/` lines up with the same folder in every other language.
* **Graph algorithms take plain inputs**: `n`, an edge slice of `(u, v)` or `(u, v, weight)`
  tuples, `directed` and `source` where they matter, for example
  `bfs(6, &edges, false, 0)`. `algorithms/graphutil` turns them into adjacency lists that keep
  edge input order (an undirected edge goes into both lists at insertion time).
* **`Option` instead of `-1`, `Result` instead of exceptions.** "Not found" is `None`
  (`index_of`, `find`, `binary_search`, `coin_change`, unreachable vertices in `dijkstra`) and
  failures are `Err(DsaError::...)`. The regression suite maps `None` to the fixtures' `-1` and
  `Err` to `"error"`.
* **Rust names**: the fixtures' `size` is `len()` and `to_list` is `to_vec()`, following `Vec`.
  The array, the deque and the linked lists also have `iter()`; these, the search trees, the heaps,
  the hash tables and the trie implement `FromIterator` (so `collect()` works).
* **Indexes are `usize`**, so a negative index cannot even be passed. The fixtures' `get(-1)`
  case is reported as `"error"` by the test harness when it converts the argument.
* **No `unsafe`, no panics** in library code, except `expect` on internal invariants in the
  linked list and red-black tree arenas (documented; a failure there would be a bug in the module itself).
* **Deep structures, small stacks**: an unbalanced BST and a naive quicksort can recurse `n`
  levels deep. The BST walks iteratively (and implements `Drop` by hand) and quicksort recurses
  only into the smaller half; regression tests run them on a 256 KiB thread stack to prove it.

## Lessons
| Area | Lesson | Folder | Key API |
|---|---|---|---|
| Data structures | Dynamic array | [datastructures/array](datastructures/array/README.md) | `DynamicArray` |
| | Linked lists | [datastructures/linkedlist](datastructures/linkedlist/README.md) | `CircularLinkedList`, `DoublyLinkedList`, `LinkedList` |
| | Stack | [datastructures/stack](datastructures/stack/README.md) | `Stack` |
| | Queue and deque | [datastructures/queue](datastructures/queue/README.md) | `Deque`, `Queue` |
| | Binary search tree | [datastructures/binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree` |
| | Hash tables | [datastructures/hashtable](datastructures/hashtable/README.md) | `ChainingHashTable`, `LinearProbingHashTable` |
| | Heaps and priority queue | [datastructures/heap](datastructures/heap/README.md) | `MinHeap`, `MaxHeap`, `PriorityQueue` |
| | Binary tree | [datastructures/binarytree](datastructures/binarytree/README.md) | `BinaryTree` |
| | Balanced trees | [datastructures/balancedtree](datastructures/balancedtree/README.md) | `AvlTree`, `RedBlackTree` |
| | Trie | [datastructures/trie](datastructures/trie/README.md) | `Trie` |
| | Graph | [datastructures/graph](datastructures/graph/README.md) | `AdjacencyListGraph`, `AdjacencyMatrixGraph` |
| | Disjoint set (union-find) | [datastructures/disjointset](datastructures/disjointset/README.md) | `DisjointSet` |
| | Range queries | [datastructures/rangequery](datastructures/rangequery/README.md) | `FenwickTree`, `SegmentTree` |
| | Strings | [datastructures/string](datastructures/string/README.md) | `StringBuilder`, `reverse_words`, `is_anagram`, `rle_encode`, `rle_decode`, `longest_common_prefix` |
| | Matrix | [datastructures/matrix](datastructures/matrix/README.md) | `Matrix` |
| Sorting | [index](algorithms/sorting/README.md) | [bubblesort](algorithms/sorting/bubblesort/README.md), [selectionsort](algorithms/sorting/selectionsort/README.md), [insertionsort](algorithms/sorting/insertionsort/README.md), [mergesort](algorithms/sorting/mergesort/README.md), [quicksort](algorithms/sorting/quicksort/README.md), [heapsort](algorithms/sorting/heapsort/README.md), [countingsort](algorithms/sorting/countingsort/README.md), [radixsort](algorithms/sorting/radixsort/README.md), [bucketsort](algorithms/sorting/bucketsort/README.md), [shellsort](algorithms/sorting/shellsort/README.md), [timsort](algorithms/sorting/timsort/README.md) | `bubble_sort`, `selection_sort`, `insertion_sort`, `merge_sort`, `quick_sort`, `heap_sort`, `counting_sort`, `radix_sort`, `bucket_sort`, `shell_sort`, `tim_sort` |
| Searching | [index](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md), [binarysearch](algorithms/searching/binarysearch/README.md), [jumpsearch](algorithms/searching/jumpsearch/README.md), [interpolationsearch](algorithms/searching/interpolationsearch/README.md), [exponentialsearch](algorithms/searching/exponentialsearch/README.md), [ternarysearch](algorithms/searching/ternarysearch/README.md), [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | `linear_search`, `lower_bound`, `binary_search`, `search_rotated`, `jump_search`, `interpolation_search`, `exponential_search`, `ternary_search`, `ship_within_days`, `min_eating_speed`, `integer_sqrt` |
| Graph traversal | [index](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md), [dfs](algorithms/graphtraversal/dfs/README.md), [cycledetection](algorithms/graphtraversal/cycledetection/README.md), [connectedcomponents](algorithms/graphtraversal/connectedcomponents/README.md), [bipartitecheck](algorithms/graphtraversal/bipartitecheck/README.md) | `bfs`, `dfs`, `has_cycle`, `connected_components`, `is_bipartite`, `bipartite_coloring` |
| Shortest path | [index](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md), [bellmanford](algorithms/shortestpath/bellmanford/README.md), [floydwarshall](algorithms/shortestpath/floydwarshall/README.md), [astar](algorithms/shortestpath/astar/README.md) | `dijkstra`, `bellman_ford`, `floyd_warshall`, `astar_grid` |
| Minimum spanning tree | [index](algorithms/minimumspanningtree/README.md) | [kruskal](algorithms/minimumspanningtree/kruskal/README.md), [prim](algorithms/minimumspanningtree/prim/README.md) | `kruskal`, `prim` |
| Graph ordering | [index](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md), [topologicalsortdfs](algorithms/graphordering/topologicalsortdfs/README.md), [kosaraju](algorithms/graphordering/kosaraju/README.md), [tarjan](algorithms/graphordering/tarjan/README.md) | `topological_sort_kahn`, `topological_sort_dfs`, `kosaraju`, `tarjan` |
| Dynamic programming | [index](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md), [knapsack](algorithms/dynamicprogramming/knapsack/README.md), [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md), [longestincreasingsubsequence](algorithms/dynamicprogramming/longestincreasingsubsequence/README.md), [editdistance](algorithms/dynamicprogramming/editdistance/README.md), [coinchange](algorithms/dynamicprogramming/coinchange/README.md), [matrixchainmultiplication](algorithms/dynamicprogramming/matrixchainmultiplication/README.md) | `fibonacci_memo`, `fibonacci_bottom_up`, `fibonacci`, `knapsack`, `lcs`, `lis_length`, `lis_sequence`, `edit_distance`, `coin_change`, `matrix_chain` |
| Greedy | [index](algorithms/greedy/README.md) | [activityselection](algorithms/greedy/activityselection/README.md), [fractionalknapsack](algorithms/greedy/fractionalknapsack/README.md), [huffmancoding](algorithms/greedy/huffmancoding/README.md), [jobsequencing](algorithms/greedy/jobsequencing/README.md) | `activity_selection`, `fractional_knapsack`, `huffman_codes`, `huffman_total_bits`, `job_sequencing` |
| Backtracking | [index](algorithms/backtracking/README.md) | [nqueens](algorithms/backtracking/nqueens/README.md), [sudokusolver](algorithms/backtracking/sudokusolver/README.md), [permutations](algorithms/backtracking/permutations/README.md), [subsets](algorithms/backtracking/subsets/README.md), [ratinamaze](algorithms/backtracking/ratinamaze/README.md) | `n_queens_solutions`, `n_queens_count`, `sudoku_solve`, `permutations`, `subsets`, `rat_in_maze` |
| Divide and conquer | [index](algorithms/divideandconquer/README.md) | [mergesort](algorithms/divideandconquer/mergesort/README.md), [quickselect](algorithms/divideandconquer/quickselect/README.md), [closestpair](algorithms/divideandconquer/closestpair/README.md), [strassen](algorithms/divideandconquer/strassen/README.md) | `merge_sort_count_inversions`, `quickselect`, `closest_pair`, `strassen` |
| Two pointers | [index](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md), [removeduplicates](algorithms/twopointers/removeduplicates/README.md), [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md), [threesum](algorithms/twopointers/threesum/README.md), [validpalindrome](algorithms/twopointers/validpalindrome/README.md) | `pair_sum`, `remove_duplicates`, `max_area`, `three_sum`, `is_palindrome` |
| Sliding window | [index](algorithms/slidingwindow/README.md) | [maxsumsubarray](algorithms/slidingwindow/maxsumsubarray/README.md), [longestsubstringwithoutrepeats](algorithms/slidingwindow/longestsubstringwithoutrepeats/README.md), [minimumwindowsubstring](algorithms/slidingwindow/minimumwindowsubstring/README.md) | `max_sum_subarray`, `longest_substring_without_repeats`, `minimum_window_substring` |
| String matching | [index](algorithms/stringmatching/README.md) | [naive](algorithms/stringmatching/naive/README.md), [kmp](algorithms/stringmatching/kmp/README.md), [rabinkarp](algorithms/stringmatching/rabinkarp/README.md), [zalgorithm](algorithms/stringmatching/zalgorithm/README.md), [manacher](algorithms/stringmatching/manacher/README.md) | `naive_search`, `prefix_function`, `kmp_search`, `rabin_karp_hash`, `rabin_karp_search`, `z_array`, `z_search`, `manacher` |
| Bit manipulation | [index](algorithms/bitmanipulation/README.md) | [countsetbits](algorithms/bitmanipulation/countsetbits/README.md), [poweroftwo](algorithms/bitmanipulation/poweroftwo/README.md), [singlenumber](algorithms/bitmanipulation/singlenumber/README.md), [bitmasksubsets](algorithms/bitmanipulation/bitmasksubsets/README.md) | `count_set_bits`, `is_power_of_two`, `single_number`, `bitmask_subsets` |
| Math | [index](algorithms/math/README.md) | [gcdlcm](algorithms/math/gcdlcm/README.md), [sieve](algorithms/math/sieve/README.md), [fastpower](algorithms/math/fastpower/README.md), [modularinverse](algorithms/math/modularinverse/README.md) | `gcd`, `lcm`, `sieve`, `fast_power`, `mod_inverse` |

Support code for the graph lessons: [graphutil](algorithms/graphutil/README.md).

## The test suites
**Integration** (`tests/integration/`), one file per scenario, seeded random inputs so failures
reproduce:

| File | Topics combined |
|---|---|
| `algorithms_sorting_then_searching.rs` | every sort's output works with `binary_search`, `lower_bound` and `linear_search` |
| `algorithms_core_all_sorts_agree.rs` | all 11 sorts agree with `slice::sort`; the stable ones keep record order |
| `algorithms_core_sorted_searches_agree.rs` | jump, interpolation and exponential search agree with binary search |
| `algorithms_graph_traversals_agree.rs` | BFS, DFS and Dijkstra reach the same vertex set; BFS grows the tutorial queue |
| `algorithms_core_shortest_paths_agree.rs` | Dijkstra, Bellman-Ford and Floyd-Warshall agree |
| `algorithms_core_mst_kruskal_prim_agree.rs` | Kruskal and Prim: same total weight, `n − components` edges |
| `algorithms_core_graph_ordering_agree.rs` | Kosaraju vs Tarjan; both topological sorts valid exactly on DAGs |
| `algorithms_topologicalsortkahn_random_dags.rs` | Kahn's order respects random DAG edges; a back edge empties it |
| `algorithms_dynamicprogramming_vs_brute_force.rs` | coin change and knapsack vs brute force |
| `algorithms_more_dynamicprogramming_vs_brute_force.rs` | LIS, edit distance, matrix chain and other lessons vs slow oracles |
| `algorithms_coinchange_equals_dijkstra.rs` | coin change vs Dijkstra on the amount graph |
| `algorithms_more_quickselect_matches_sorting.rs` | quickselect and inversion counting vs the sorting lessons |
| `algorithms_more_strassen_vs_naive.rs` | Strassen vs the schoolbook product, padding included |
| `algorithms_more_string_search_agree.rs` | naive, KMP, Rabin-Karp and Z agree |
| `algorithms_more_subsets_backtracking_vs_bitmask.rs` | backtracking subsets vs bitmask subsets |
| `algorithms_more_number_theory_agree.rs` | sieve, fast power, modular inverse and gcd checked against each other |
| `algorithms_removeduplicates_matches_bst.rs` | `remove_duplicates(sorted)` equals BST in-order |
| `algorithms_pairsum_on_sorted_output.rs` | `pair_sum` on merge sort output vs brute force |
| `datastructures_bst_inorder_matches_sorting.rs` | BST in-order equals `merge_sort` of the distinct values |
| `datastructures_balanced_trees_match_bst.rs` | AVL and red-black trees hold the same set as the BST |
| `datastructures_hashtables_match_std_hashmap.rs` | both hash tables vs `std::collections::HashMap` |
| `datastructures_heap_drain_matches_heapsort.rs` | draining a heap equals `heap_sort` / `merge_sort` |
| `datastructures_rangequery_vs_brute_force.rs` | segment tree and Fenwick tree vs a plain array |
| `datastructures_trie_autocomplete_matches_sorted_filter.rs` | trie autocomplete vs a sorted filter |
| `datastructures_disjointset_matches_graph_components.rs` | union-find groups vs BFS over the graph lesson (on the deque) |
| `datastructures_stack_reverses_queue.rs` | reverse a queue with the stack |
| `datastructures_linkedlist_array_mergesort_roundtrip.rs` | linked list → dynamic array → merge sort round trip |

**Regression** (`tests/regression/`): at least one `<area>_<name>[_...]_fixture.rs` per file in
`../fixtures/regression/{datastructures,algorithms}/` (the guard test
`support::every_fixture_file_has_a_test_file` fails if a fixture file has no such test file; the
graph lessons replay `graphtraversal.json`, `shortestpath.json`, `minimumspanningtree.json` and
`graphordering.json`), plus `*_named_bugs.rs` files, where each test name says which bug it
prevents, for example `quick_sort_on_10000_sorted_elements_does_not_overflow_the_stack`,
`queue_wrap_then_grow_keeps_fifo_order` and
`bst_remove_root_with_two_children_uses_in_order_successor`. `lessons_every_lesson_has_a_demo.rs`
checks that every lesson folder has a `demo.rs` with a `fn main`, registered in `Cargo.toml` under
its lesson name, so a new lesson without a demo fails the suite.

## Adding a lesson

Everything a new lesson needs goes in **new files** plus one line in the `mod.rs` of the
category or topic you own. Nothing central needs editing.

**Code and README**

* Algorithm: create `algorithms/<category>/<algorithm>/mod.rs` and `README.md` (what it is, how it
  works step by step, complexity, when to use it, a usage snippet, common mistakes), then add
  `pub mod <algorithm>;` to `algorithms/<category>/mod.rs` and add a linked row to
  `algorithms/<category>/README.md`. Graph
  algorithms take `(n, edges: &[E], directed, source)` with `E: graphutil::Edge` and build
  adjacency lists with `graphutil::adjacency` / `graphutil::weighted_adjacency`.
* Data structure: every topic folder already exists with its `mod.rs` and `README.md`. A new
  variant (like `queue/deque.rs` or `linkedlist/doubly.rs`) is another file in the same folder,
  declared with `pub mod <file>;` in that topic's `mod.rs` and described in its README.
* Every public item needs a doc comment (`#![warn(missing_docs)]`, and `make lint` denies
  warnings); put Big-O in the doc comments and a runnable example where it helps.
* Give it a demo: add `demo.rs` next to the lesson's `mod.rs` (a `//!` header saying what it shows
  and how to run it, then `fn main` printing a heading and one line per step, with an edge case
  and an error path; deterministic, no network), register it in `Cargo.toml` as
  `[[example]] name = "<topic>"` or `"<category>_<algorithm>"`, `path = "<folder>/demo.rs"`, and
  add a `## How to run` section to the lesson's README. Do not add `mod demo;` anywhere.

**Tests**

* Unit: `#[cfg(test)] mod tests { ... }` at the bottom of the lesson's own `mod.rs`. New sorts can
  use `crate::algorithms::sorting::testsupport::{check_sorts_i64, stability_case}`.
* Integration: a new file `tests/integration/<area>_<scenario>.rs` (`area` = `algorithms` or
  `datastructures`). Random data: `use crate::support::SplitMix64;`.
* Regression, fixtures: a new file `tests/regression/<area>_<name>_fixture.rs` for
  `../fixtures/regression/<area>/<name>.json` (several files may cover one fixture:
  `<area>_<name>_<anything>_fixture.rs`). Helpers in `crate::support`: `load("algorithms/x.json")`
  (path relative to `dsa/fixtures/regression`), `field`, `list`, `int`, `uint`, `text`, `boolean`,
  `ints`, `usizes`, `u64s`, `weighted_edges` (graph edges as `(u, v, w)`), `index_or_minus_one`,
  `result`, `error`, `done`, `int_arg`, `index_arg`, and
  `run_scripts("datastructures/x.json", Type::new, |obj, op, args| ...)` for operation scripts.
  A new sort runs the sorting fixture with
  `check_sorting_fixture(&[("bubble_sort", bubble_sort::<i64>)])`. Two more helper modules sit
  beside `support.rs`: `crate::core_regression_helpers` (graph-case readers such as
  `vertex_count`, `directed`, `source`, `signed_edges`, `unsigned_edges`, `groups`, `or_error`)
  and `crate::datastructures_ds_replay` (`run_keyed_scripts` for fixture keys other than
  `"cases"` with constructor `args`, `function_cases`, `some_or_error`, `int_rows`).
* Regression, named bugs: a new file such as `tests/regression/algorithms_<category>_named_bugs.rs`;
  `crate::support::with_small_stack` runs a closure on a 256 KiB stack.

**Files that must not need editing**: `lib.rs`, `algorithms/mod.rs`, `datastructures/mod.rs`,
`algorithms/graphutil/mod.rs`, `build.rs`, `Cargo.toml` (apart from appending the new lesson's
`[[example]]` table), `Makefile` (`run-all` reads the example names from `Cargo.toml`), `tests/*/main.rs`,
`tests/*/support.rs`, `tests/regression/core_regression_helpers.rs`,
`tests/regression/datastructures_ds_replay.rs`, and other lessons' files (including existing test
files such as `algorithms_sorting_fixture.rs`).
