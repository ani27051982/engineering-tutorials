# Data structures and algorithms in Rust

The Rust edition of the DSA tutorials: ten topics, each a module in its own folder with a
`README.md`, plus unit, integration and regression tests. The same topics, folder names and
shared fixtures exist for Java, Python, Node.js, Go and R (see `../../CONTRIBUTING.md`).

## Layout

```
dsa/rust/
├── Cargo.toml            crate `dsa`, edition 2021, lib at lib.rs, serde_json as dev-dependency only
├── Cargo.lock
├── Makefile              test-unit, test-integration, test-regression, test (+ test-doc, lint)
├── lib.rs                crate root: declares the modules below
├── error.rs              DsaError, the one error type shared by every topic
├── datastructures/
│   ├── mod.rs
│   ├── array/            mod.rs (DynamicArray) + README.md
│   ├── linkedlist/       mod.rs (LinkedList)   + README.md
│   ├── stack/            mod.rs (Stack)        + README.md
│   ├── queue/            mod.rs (Queue)        + README.md
│   └── binarysearchtree/ mod.rs (BinarySearchTree) + README.md
├── algorithms/
│   ├── mod.rs
│   ├── sorting/          insertion, merge, quick, heap, counting sort
│   ├── searching/        linear, lower_bound, binary (leftmost), rotated, integer_sqrt
│   ├── graph/            Graph: bfs, dfs, dijkstra, topological_sort
│   ├── dynamicprogramming/ fibonacci (memo + bottom-up), coin_change, lcs, knapsack
│   └── twopointers/      pair_sum, remove_duplicates, is_palindrome, max_area
└── tests/
    ├── integration/      main.rs + one file per cross-topic scenario
    └── regression/       main.rs, fixture loader, fixture tests, named_bugs.rs
```

Unit tests are not under `tests/`: see the notes below.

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

Run one test by name with a filter, for example `cargo test --lib queue` or
`cargo test --test regression quick_sort`. `cargo doc --no-deps --open` renders all the doc
comments as a browsable book.

## Rust-specific notes

* **Unit tests live inside the code** (`#[cfg(test)] mod tests` at the bottom of each `mod.rs`).
  That is the Rust idiom: the test module can see private items (for example the linked list's
  arena) and is compiled only for `cargo test`. Integration and regression tests sit in `tests/`
  and, like real users, see only the public API.
* **`tests/<suite>/main.rs`**: each suite is one test binary made of several files (`mod`
  declarations), so helpers such as the seeded random generator or the fixture loader are shared
  without becoming test binaries of their own.
* **The library lives at the folder root** (`[lib] path = "lib.rs"`) instead of `src/`, so
  `dsa/rust/datastructures/array/` lines up with the same folder in every other language.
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
* **Generics**: the containers and sorts are generic (`T`, `T: Ord`, `T: Clone` where needed);
  tests use `i64` to match the JSON fixtures, plus strings in a few unit tests.

## Topics

| Area | Topic | Folder | Key API |
|---|---|---|---|
| Data structures | Dynamic array | [datastructures/array](datastructures/array/README.md) | `DynamicArray<T>` |
| | Singly linked list | [datastructures/linkedlist](datastructures/linkedlist/README.md) | `LinkedList<T>` |
| | Stack | [datastructures/stack](datastructures/stack/README.md) | `Stack<T>` |
| | Queue (circular buffer) | [datastructures/queue](datastructures/queue/README.md) | `Queue<T>` |
| | Binary search tree | [datastructures/binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree<T>` |
| Algorithms | Sorting | [algorithms/sorting](algorithms/sorting/README.md) | `insertion_sort`, `merge_sort`, `quick_sort`, `heap_sort`, `counting_sort` |
| | Searching | [algorithms/searching](algorithms/searching/README.md) | `linear_search`, `binary_search`, `lower_bound`, `search_rotated`, `integer_sqrt` |
| | Graph | [algorithms/graph](algorithms/graph/README.md) | `Graph::{bfs, dfs, dijkstra, topological_sort}` |
| | Dynamic programming | [algorithms/dynamicprogramming](algorithms/dynamicprogramming/README.md) | `fibonacci_memo`, `fibonacci_bottom_up`, `coin_change`, `lcs`, `knapsack` |
| | Two pointers | [algorithms/twopointers](algorithms/twopointers/README.md) | `pair_sum`, `remove_duplicates`, `is_palindrome`, `max_area` |

## The test suites

**Integration** (`tests/integration/`), with seeded random inputs so failures reproduce:

| File | Topics combined |
|---|---|
| `sorting_then_searching.rs` | every sort's output works with `binary_search` and `lower_bound` for every element |
| `bst_matches_sorting.rs` | BST in-order equals `merge_sort` of the distinct inserted values |
| `graph_traversals_agree.rs` | BFS, DFS and Dijkstra reach the same vertex set; BFS grows the tutorial queue |
| `stack_queue_list_array.rs` | reverse a queue with the stack; linked list → dynamic array → merge sort round trip |
| `dp_cross_checks.rs` | coin change and knapsack vs brute force; coin change vs Dijkstra on an amount graph |
| `dedup_matches_bst.rs` | `remove_duplicates(merge_sort(xs))` equals BST in-order of `xs` |

**Regression** (`tests/regression/`): all ten files in `../fixtures/regression/` (a guard test
fails if a new fixture file appears without a Rust test), plus `named_bugs.rs`, where each test
name says which bug it prevents, for example
`quick_sort_on_10000_sorted_elements_does_not_overflow_the_stack`,
`queue_wrap_then_grow_keeps_fifo_order` and
`bst_remove_root_with_two_children_uses_in_order_successor`.
