# Heaps and priority queue (R)

| Variant | File | Class |
|---|---|---|
| Binary heap with any ordering (the shared engine) | [`binary_heap.R`](binary_heap.R) | `BinaryHeap` |
| Min-heap of numbers | [`min_heap.R`](min_heap.R) | `MinHeap` (inherits `BinaryHeap`) |
| Max-heap of numbers | [`max_heap.R`](max_heap.R) | `MaxHeap` (inherits `BinaryHeap`) |
| Stable min-priority queue of (priority, value) | [`priority_queue.R`](priority_queue.R) | `PriorityQueue` (uses a `BinaryHeap`) |

## Concept
A **binary heap** is a complete binary tree stored level by level in an array,
with the **heap property**: no item comes before its parent. In a min-heap
every parent is ≤ its children, so the root is the minimum; a max-heap is
the mirror image. Siblings are not ordered at all: the heap is only
*partially* sorted, which is exactly why it is cheaper to maintain than a
sorted list.

With 0-based positions the children of `i` are `2i + 1` and `2i + 2` and the
parent of `i` is `(i - 1) %/% 2`; the R list is 1-based, so position `i` is
stored at `items[[i + 1]]`.

```
        1            array: [1, 3, 2, 7, 4]
      /   \          children of 3 (position 1): 7 (position 3), 4 (position 4)
     3     2
    / \
   7   4
```

## How it works
* **push(x)**: append `x` as the last leaf, then **sift up**: swap with the
  parent while it comes before the parent. At most `log2 n` swaps.
* **pop()**: take the root; move the last leaf to the root and **sift down**:
  swap with the child that comes first (the *smaller* child in a min-heap)
  until neither child comes before it. With a single item there is nothing
  to move.
* **heapify(xs)**: replace the contents and build bottom-up: sift down every
  internal node from position `n/2 - 1` back to 0. Most nodes are near the
  bottom and move a level or two, so the total is O(n), not O(n log n).
* **drain()**: pop until empty. Draining a min-heap is **heap sort**.
* **PriorityQueue**: a binary heap of entries `(priority, seq, value)` ordered
  by `(priority, seq)`, where `seq` is a per-queue counter incremented on every
  push and never reset. Equal priorities then come out in insertion order
  (FIFO); a plain heap would scramble them.

## Complexity
| Operation | Time |
|---|---|
| `push`, `pop` | O(log n) |
| `peek`, `size`, `is_empty` | O(1) |
| `heapify` | O(n) |
| `drain` | O(n log n) |

Space O(n). The backing list keeps spare room and doubles when full,
because shrinking an R list by one element copies it.

## When to use / when not
* Repeatedly taking the smallest (or largest) item while items keep arriving:
  Dijkstra and Prim, event simulation, task scheduling, merging k sorted
  lists, the k largest items of a stream.
* Not for searching for an arbitrary item (O(n)) or iterating in sorted order
  without consuming the heap (use a [balanced tree](../balancedtree/README.md)).

## API
| Method | `MinHeap` / `MaxHeap` | `PriorityQueue` |
|---|---|---|
| `push(...)` | `push(x)`, `x` a number | `push(priority, value)` |
| `pop()`, `peek()` | the number; `tutorial_empty_error` when empty | `list(priority, value)`; same error |
| `heapify(xs)` | replaces the contents | — |
| `drain()` | list in pop order | list of `list(priority, value)` |
| `size()`, `is_empty()` | integer, logical | integer, logical |

`BinaryHeap$new(before)` takes any function `before(a, b)` that returns
`TRUE` when `a` must come out before `b`.

## Usage
```r
source("load_all.R")
h <- MinHeap$new()
h$heapify(c(5, 2, 8, 1))
h$pop()                 # 1
unlist(h$drain())       # 2 5 8
pq <- PriorityQueue$new()
pq$push(2, "write"); pq$push(1, "plan"); pq$push(2, "test")
pq$pop()                # list(1, "plan")
pq$pop()                # list(2, "write"): equal priorities are FIFO
```

## Common mistakes
* **Sift-down swapping with the left child** (or the first child that is
  smaller) instead of the *smallest* child.
* **Popping the last element** and then sifting the stale root.
* Expecting a heap to be stable: equal priorities need the sequence number.
* Building with n pushes (O(n log n)) when `heapify` does it in O(n).
* Off-by-one parent/child formulas when mixing 0-based math with R's 1-based lists.

## How to run
[`binary_heap.R`](binary_heap.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/heap/binary_heap.R
```

## Related lessons
* [Heap sort](../../algorithms/sorting/heapsort/README.md): the same sift-down,
  in place on a vector; an integration test checks `MinHeap$drain()` against it.
* [Dijkstra](../../algorithms/shortestpath/dijkstra/README.md) uses a min-heap
  (`GraphMinHeap` in `algorithms/graphutil`).
