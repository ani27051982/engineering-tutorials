# Heaps (`MinHeap`, `MaxHeap`, `PriorityQueue`)

## What it is
A **binary heap** gives instant access to the smallest (min-heap) or largest
(max-heap) element and removes it in O(log n). It is the standard way to build
a **priority queue**: "always serve the most urgent item next".
`PriorityQueue` here is a min-priority queue of `(priority, value)` pairs that is
**stable**: equal priorities come out first in, first out.

## How it works
The heap is a complete binary tree stored level by level in a plain list: the
children of index `i` are `2i + 1` and `2i + 2`, the parent is `(i - 1) // 2`.

```
min-heap [1, 3, 2, 7, 4]          1
                                 / \
                                3   2
                               / \
                              7   4
```

Heap property (min-heap): every parent `<=` its children. Two repairs keep it:

1. **push**: append at the end, then **sift up**: swap with the parent while smaller.
2. **pop**: remember the root, move the LAST element to the root, then **sift down**:
   swap with the **smaller** child while larger than it. (With a single element left,
   just remove it.)
3. **heapify(list)**: replace the contents and sift down every inner node from
   `n // 2 - 1` back to 0. Most nodes are near the bottom and move little, so this
   is O(n), cheaper than n pushes.

`MaxHeap` is the same code with the comparison flipped.

**Stable priority queue**: a heap is not stable (sifting reorders equal keys), so
each entry is stored as `(priority, sequence_number, value)`; the sequence number is
a per-queue counter incremented on every push and never reset. Ties on priority are
broken by arrival order, and the value itself is never compared.

## Complexity
| Operation | Time |
|---|---|
| `push`, `pop` | O(log n) |
| `peek`, `size`, `is_empty` | O(1) |
| `heapify` | O(n) |
| `drain` | O(n log n) |
| space | O(n) |

## API
| Method | Returns | Errors |
|---|---|---|
| `MinHeap(values=())`, `MaxHeap(values=())` | heap built with `heapify` | |
| `push(x)` | `None` | |
| `pop()`, `peek()` | min (or max) | `IndexError` when empty |
| `heapify(list)` | `None`, replaces the contents | |
| `drain()` | every element in pop order; the heap is then empty | |
| `size()`, `is_empty()` | | |
| `PriorityQueue().push(priority, value)` | `None` | |
| `PriorityQueue.pop()`, `peek()` | `[priority, value]` | `IndexError` when empty |
| `PriorityQueue.drain()` | list of `[priority, value]` | |

## When to use it
* Scheduling, event simulation, Dijkstra and Prim, "k smallest/largest", merging k
  sorted lists, running medians (two heaps), heap sort.
* Not for searching an arbitrary element (O(n)) or iterating in sorted order without
  destroying the heap: use a balanced tree. In real Python use `heapq` (with
  `(priority, counter, value)` tuples for stability, exactly as here).

## Usage
```python
from datastructures.heap import MaxHeap, MinHeap, PriorityQueue

heap = MinHeap([5, 1, 4])
heap.push(2)
assert heap.pop() == 1 and heap.peek() == 2
assert MaxHeap([5, 1, 4]).drain() == [5, 4, 1]

jobs = PriorityQueue()
jobs.push(2, "write tests")
jobs.push(1, "fix bug")
jobs.push(2, "write docs")     # same priority as "write tests": comes after it
assert jobs.drain() == [[1, "fix bug"], [2, "write tests"], [2, "write docs"]]
```

## Common mistakes
* Sift-down swapping with the LEFT child (or the larger one in a min-heap) instead of
  the smaller child.
* Popping the last element: moving it to the root and sifting a stale value.
* Expecting a heap to be stable; add a sequence number.
* Building with n pushes (O(n log n)) when bottom-up heapify is O(n).
* Off-by-one parent/child formulas when switching between 0- and 1-based arrays.

## How to run
Run the demo in `main()` at the end of `binary_heap.py`; it prints each step of the lesson, the max-heap and the priority queue included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.heap.binary_heap
```

## Related lessons
[heapsort](../../algorithms/sorting/heapsort/README.md) (sorting in place with a max-heap),
[dijkstra](../../algorithms/shortestpath/dijkstra/README.md) (priority queue of distances),
[queue](../queue/README.md) (FIFO without priorities), [balancedtree](../balancedtree/README.md).
