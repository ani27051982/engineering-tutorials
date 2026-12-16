# Data structures and algorithms in Rust

The Rust edition of the DSA tutorials. Every data structure has its own folder under
`datastructures/`, and every algorithm has its own folder under `algorithms/<category>/`, each with
a `mod.rs` (code + unit tests) and a `README.md` (the lesson). The same folder names and shared
fixtures exist for Java, Python, Node.js, Go and R (see `../../CONTRIBUTING.md`).

## Layout

```
dsa/rust/
├── Cargo.toml            crate `dsa`, edition 2021, lib at lib.rs, serde_json as dev-dependency only
├── Cargo.lock
├── Makefile              test-unit, test-integration, test-regression, test (+ test-doc, lint, fmt)
├── build.rs              declares every test file of tests/integration and tests/regression
├── lib.rs                crate root: `pub mod algorithms; pub mod datastructures; pub mod error;`
├── error.rs              DsaError, the one error type shared by every lesson
├── datastructures/
│   ├── mod.rs            declares all 15 topics (built or not)
│   ├── array/            DynamicArray<T>
│   ├── linkedlist/       LinkedList<T> (singly); doubly, circular coming
│   ├── stack/            Stack<T>
│   ├── queue/            Queue<T> (circular buffer); deque coming
│   ├── binarysearchtree/ BinarySearchTree<T>
│   ├── hashtable/        coming
│   ├── heap/             coming
│   ├── binarytree/       coming
│   ├── balancedtree/     coming
│   ├── trie/             coming
│   ├── graph/            coming
│   ├── disjointset/      coming
│   ├── rangequery/       coming
│   ├── string/           coming
│   └── matrix/           coming
├── algorithms/
│   ├── mod.rs            declares all 15 categories + graphutil
│   ├── graphutil/        support code: (n, edges, directed) -> adjacency lists
│   ├── sorting/          insertionsort/ mergesort/ quicksort/ heapsort/ countingsort/  (+6 coming)
│   ├── searching/        linearsearch/ binarysearch/ binarysearchonanswer/  (+4 coming)
│   ├── graphtraversal/   bfs/ dfs/  (+3 coming)
│   ├── shortestpath/     dijkstra/  (+3 coming)
│   ├── minimumspanningtree/  coming: kruskal, prim
│   ├── graphordering/    topologicalsortkahn/  (+3 coming)
│   ├── dynamicprogramming/  fibonacci/ knapsack/ longestcommonsubsequence/ coinchange/  (+3 coming)
│   ├── greedy/           coming: activityselection, fractionalknapsack, huffmancoding, jobsequencing
│   ├── backtracking/     coming: nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/ coming: mergesort, quickselect, closestpair, strassen
│   ├── twopointers/      pairsum/ removeduplicates/ containerwithmostwater/ validpalindrome/  (+1 coming)
│   ├── slidingwindow/    coming: maxsumsubarray, longestsubstringwithoutrepeats, minimumwindowsubstring
│   ├── stringmatching/   coming: naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/  coming: countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/             coming: gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── integration/      main.rs, support.rs (SplitMix64), one <area>_<scenario>.rs per scenario
    └── regression/       main.rs, support.rs (fixture loader, op-script replayer),
                          one <area>_<name>_fixture.rs per fixture file, *_named_bugs.rs
```

Each category folder has a `README.md` that indexes its algorithms (built and coming) with a
one-line summary and the complexity. Unit tests are not under `tests/`: see the notes below.

## Prerequisites

* Rust stable (developed with 1.97; the crate declares `rust-version = "1.82"`).
* Network access on the first build, to download `serde_json` (used only by the tests).
* Optional: `clippy` and `rustfmt` components for `make lint` and `make fmt`.

## Running the tests

| Command | Runs | Cargo command |
|---|---|---|
| `make test-unit` | `#[cfg(test)] mod tests` inside every module | `cargo test --lib` |
| `make test-integration` | `tests/integration/main.rs` | `cargo test --test integration` |
| `make test-regression` | `tests/regression/main.rs` | `cargo test --test regression` |
| `make test` | all three | |
| `make test-doc` | the examples in the doc comments | `cargo test --doc` |
| `make lint` | clippy, warnings as errors | `cargo clippy --all-targets -- -D warnings` |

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
  Every collection also has `is_empty()`, `iter()` and `FromIterator` (so `collect()` works).
* **Indexes are `usize`**, so a negative index cannot even be passed. The fixtures' `get(-1)`
  case is reported as `"error"` by the test harness when it converts the argument.
* **No `unsafe`, no panics** in library code, except `expect` on internal invariants in the
  linked list arena (documented; a failure there would be a bug in the module itself).
* **Deep structures, small stacks**: an unbalanced BST and a naive quicksort can recurse `n`
  levels deep. The BST walks iteratively (and implements `Drop` by hand) and quicksort recurses
  only into the smaller half; regression tests run them on a 256 KiB thread stack to prove it.

## Lessons

| Area | Lesson | Folder | Key API |
|---|---|---|---|
| Data structures | Dynamic array | [datastructures/array](datastructures/array/README.md) | `DynamicArray<T>` |
| | Singly linked list | [datastructures/linkedlist](datastructures/linkedlist/README.md) | `LinkedList<T>` |
| | Stack | [datastructures/stack](datastructures/stack/README.md) | `Stack<T>` |
| | Queue (circular buffer) | [datastructures/queue](datastructures/queue/README.md) | `Queue<T>` |
| | Binary search tree | [datastructures/binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree<T>` |
| Sorting | [index](algorithms/sorting/README.md) | [insertionsort](algorithms/sorting/insertionsort/README.md), [mergesort](algorithms/sorting/mergesort/README.md), [quicksort](algorithms/sorting/quicksort/README.md), [heapsort](algorithms/sorting/heapsort/README.md), [countingsort](algorithms/sorting/countingsort/README.md) | `insertion_sort`, `merge_sort`, `quick_sort`, `heap_sort`, `counting_sort` |
| Searching | [index](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md), [binarysearch](algorithms/searching/binarysearch/README.md), [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) | `linear_search`, `binary_search`, `lower_bound`, `search_rotated`, `integer_sqrt` |
| Graph traversal | [index](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md), [dfs](algorithms/graphtraversal/dfs/README.md) | `bfs`, `dfs` |
| Shortest paths | [index](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md) | `dijkstra` |
| Graph ordering | [index](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md) | `topological_sort_kahn` |
| Dynamic programming | [index](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md), [coinchange](algorithms/dynamicprogramming/coinchange/README.md), [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md), [knapsack](algorithms/dynamicprogramming/knapsack/README.md) | `fibonacci_memo`, `fibonacci_bottom_up`, `coin_change`, `lcs`, `knapsack` |
| Two pointers | [index](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md), [removeduplicates](algorithms/twopointers/removeduplicates/README.md), [validpalindrome](algorithms/twopointers/validpalindrome/README.md), [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md) | `pair_sum`, `remove_duplicates`, `is_palindrome`, `max_area` |
| Coming | | greedy, backtracking, divideandconquer, slidingwindow, stringmatching, bitmanipulation, math, minimumspanningtree, and the 10 coming data structures | |

## The test suites

**Integration** (`tests/integration/`), one file per scenario, seeded random inputs so failures
reproduce:

| File | Topics combined |
|---|---|
| `algorithms_sorting_then_searching.rs` | every sort's output works with `binary_search`, `lower_bound` and `linear_search` |
| `algorithms_graph_traversals_agree.rs` | BFS, DFS and Dijkstra reach the same vertex set; BFS grows the tutorial queue |
| `algorithms_topologicalsortkahn_random_dags.rs` | Kahn's order respects random DAG edges; a back edge empties it |
| `algorithms_dynamicprogramming_vs_brute_force.rs` | coin change and knapsack vs brute force |
| `algorithms_coinchange_equals_dijkstra.rs` | coin change vs Dijkstra on the amount graph |
| `algorithms_removeduplicates_matches_bst.rs` | `remove_duplicates(sorted)` equals BST in-order |
| `algorithms_pairsum_on_sorted_output.rs` | `pair_sum` on merge sort output vs brute force |
| `datastructures_bst_inorder_matches_sorting.rs` | BST in-order equals `merge_sort` of the distinct values |
| `datastructures_stack_reverses_queue.rs` | reverse a queue with the stack |
| `datastructures_linkedlist_array_mergesort_roundtrip.rs` | linked list → dynamic array → merge sort round trip |

**Regression** (`tests/regression/`): one `<area>_<name>_fixture.rs` per file in
`../fixtures/regression/{datastructures,algorithms}/` (the guard test
`support::every_fixture_file_has_a_test_file` fails if a fixture file has no such test file),
plus `datastructures_named_bugs.rs` and `algorithms_named_bugs.rs`, where each test name says which
bug it prevents, for example `quick_sort_on_10000_sorted_elements_does_not_overflow_the_stack`,
`queue_wrap_then_grow_keeps_fifo_order` and
`bst_remove_root_with_two_children_uses_in_order_successor`.

## Adding a lesson

Everything a new lesson needs goes in **new files** plus one line in the `mod.rs` of the
category or topic you own. Nothing central needs editing.

**Code and README**

* Algorithm: create `algorithms/<category>/<algorithm>/mod.rs` and `README.md` (what it is, how it
  works step by step, complexity, when to use it, a usage snippet, common mistakes), then add
  `pub mod <algorithm>;` to `algorithms/<category>/mod.rs` and fill in its row in
  `algorithms/<category>/README.md` (change "coming" to "built" and link the folder). Graph
  algorithms take `(n, edges: &[E], directed, source)` with `E: graphutil::Edge` and build
  adjacency lists with `graphutil::adjacency` / `graphutil::weighted_adjacency`.
* Data structure: replace the placeholder `datastructures/<topic>/mod.rs` and `README.md`. A
  variant (deque, doubly linked list, ...) is another file in the same folder, declared with
  `pub mod <file>;` in that topic's `mod.rs`.
* Every public item needs a doc comment (`#![warn(missing_docs)]`, and `make lint` denies
  warnings); put Big-O in the doc comments and a runnable example where it helps.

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
  `check_sorting_fixture(&[("bubble_sort", bubble_sort::<i64>)])`.
* Regression, named bugs: a new file such as `tests/regression/algorithms_<category>_named_bugs.rs`;
  `crate::support::with_small_stack` runs a closure on a 256 KiB stack.

**Files that must not need editing**: `lib.rs`, `algorithms/mod.rs`, `datastructures/mod.rs`,
`algorithms/graphutil/mod.rs`, `build.rs`, `Cargo.toml`, `Makefile`, `tests/*/main.rs`,
`tests/*/support.rs`, and other lessons' files (including other agents' test files such as
`algorithms_sorting_fixture.rs`).
