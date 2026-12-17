# Heaps and priority queue (Rust)

| Type | File | `pop` returns |
|---|---|---|
| `MinHeap<T>` | [`mod.rs`](mod.rs) | the smallest value |
| `MaxHeap<T>` | [`mod.rs`](mod.rs) | the largest value |
| `PriorityQueue<V>` | [`priorityqueue.rs`](priorityqueue.rs) | the `(priority, value)` with the smallest priority, FIFO among equals |

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `heap`.

```bash
cd dsa/rust
cargo run --example heap    # or: make run EXAMPLE=heap
```

## What it is

A **binary heap** is a complete binary tree kept in a plain array, with one rule: every parent
comes *before* its children (smaller-or-equal in a min-heap, larger-or-equal in a max-heap). So the
root, index 0, is always the minimum (or maximum). There is no order between siblings: a heap is
much weaker than a sorted array, which is exactly why it is cheap to maintain.

## How it works

The children of index `i` are `2i + 1` and `2i + 2`; its parent is `(i − 1) / 2`. No pointers.

1. **push**: append at the end, then **sift up**: while the new value comes before its parent, swap
   them. O(log n).
2. **pop**: swap the root with the last element, remove it (O(1) at the end of a `Vec`), then
   **sift down** the new root: swap it with the child that comes **first** (the smaller one in a
   min-heap) while that child comes before it. O(log n).
3. **heapify(list)**: replace the contents with `list` and sift down every internal node from index
   `n/2 − 1` back to 0. O(n), not O(n log n): most nodes are near the bottom and move very little.
4. **drain**: pop until empty; the values come out sorted. That is heap sort.

The min-heap and max-heap share one implementation parameterised by a "comes before" function.
The priority queue stores `(priority, sequence, value)` and orders by `(priority, sequence)`, where
`sequence` is a per-queue counter incremented on every push and never reset. Equal priorities
therefore leave in insertion order (a plain heap is not stable).

## Complexity

| Operation | Time |
|---|---|
| `push`, `pop` | O(log n) |
| `peek`, `len`, `is_empty` | O(1) |
| `heapify` | O(n) |
| `drain` | O(n log n) |
| space | O(n), one array |

## When to use it

Whenever you repeatedly need "the next smallest/largest" while items keep arriving: Dijkstra and
Prim, event-driven simulation, task schedulers, merging k sorted lists, the k largest elements of a
stream (a min-heap of size k), running medians (two heaps). Use a sorted structure (balanced tree)
instead when you also need to search, delete arbitrary items, or iterate in order. In real Rust code
use `std::collections::BinaryHeap` (a max-heap; wrap items in `std::cmp::Reverse` for a min-heap).

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `push(x)` | `push(x)` | `()` |
| `pop()` / `peek()` | same | `Result<T / &T, DsaError>` (`Empty`) |
| `heapify(list)` | `heapify(vec)` | `()`, replaces the contents |
| `drain()` | same | `Vec<T>` in pop order |
| `size()` / `is_empty()` | `len()` / same | |
| priority queue `push(p, v)` | `push(p: i64, v)` | `()` |
| priority queue `pop()` / `peek()` | same | `Result<(i64, V) / (i64, &V), DsaError>` |
| priority queue `drain()` | same | `Vec<(i64, V)>` |

`MinHeap` and `MaxHeap` also implement `FromIterator` (which heapifies in O(n)).

## Usage

```rust
use dsa::datastructures::heap::priorityqueue::PriorityQueue;
use dsa::datastructures::heap::MinHeap;

let mut heap: MinHeap<i32> = [5, 3, 8, 1].into_iter().collect();
assert_eq!(heap.pop()?, 1);
assert_eq!(heap.drain(), vec![3, 5, 8]);

let mut tasks = PriorityQueue::new();
tasks.push(2, "write docs");
tasks.push(1, "fix the build");
tasks.push(2, "review PR");
assert_eq!(tasks.pop()?, (1, "fix the build"));
assert_eq!(tasks.pop()?, (2, "write docs")); // pushed before "review PR"
```

## Common mistakes

* Sifting a stale root after popping the only element (`heap_pop_last_element`).
* Swapping with the left child (or either child) instead of the one that comes first
  (`heap_sift_down_picks_smaller_child`).
* Expecting equal priorities to come out in insertion order from a plain heap
  (`priority_queue_equal_priorities_are_fifo`).
* Building a heap with n pushes (O(n log n)) when `heapify` does it in O(n).
* Off-by-one child indices when porting from 1-based textbooks (children `2i` and `2i + 1` there).

## Related lessons

[Heap sort](../../algorithms/sorting/heapsort/README.md) (the same sift-down, in place),
[Dijkstra](../../algorithms/shortestpath/dijkstra/README.md) (a priority queue of distances),
[balanced trees](../balancedtree/README.md) (ordered sets when you need more than the minimum),
[binary tree](../binarytree/README.md) (the shape a heap's array encodes).
