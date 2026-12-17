# Binary heap and priority queue (`BinaryMinHeap`, `BinaryMaxHeap`, `BinaryHeap`, `PriorityQueue`)

A **binary heap** always knows its smallest (min-heap) or largest (max-heap)
element: `peek` is O(1), `push` and `pop` are O(log n). It is a complete binary
tree stored level by level in a plain array, with no pointers.

| File | Exports |
|---|---|
| [`binary-heap.js`](binary-heap.js) | `BinaryHeap` (any comparator), `BinaryMinHeap`, `BinaryMaxHeap` (numbers) |
| [`priority-queue.js`](priority-queue.js) | `PriorityQueue`: min-priority queue of `(priority, value)`, FIFO among equal priorities |

```
array:  [1, 3, 2, 7, 4, 5]          tree:        1
index:   0  1  2  3  4  5                      /   \
                                              3     2
children of i: 2i+1, 2i+2                    / \   /
parent of i:   (i-1) >> 1                   7   4 5
```

**Heap property:** no child comes before its parent (min-heap: parent <= children).
It says nothing about siblings, so the array is NOT sorted.

## How it works
1. **push(x)**: append at the end (the tree stays complete), then *sift up*: while
   `x` should come before its parent, swap them.
2. **pop()**: remember the root, move the LAST element to the root, then *sift down*:
   swap it with the child that should come first (the smaller child in a min-heap)
   until neither child should come first. If the heap had one element, just remove it.
3. **heapify(list)**: replace the contents with `list` and sift down every internal
   node from `n/2 - 1` down to 0. This bottom-up build is **O(n)**: half the nodes are
   leaves (no work), a quarter sift at most one level, and so on.
4. **PriorityQueue** stores `{priority, sequence, value}` and orders by
   `(priority, sequence)`, where `sequence` comes from a counter incremented on every
   push. A heap is not stable; the sequence number makes ties come out first-in-first-out.

## Complexity

| Operation | Time |
|---|---|
| `push`, `pop` | O(log n) |
| `peek`, `size`, `isEmpty` | O(1) |
| `heapify` | O(n) |
| `drain` | O(n log n) |
| Space | O(n) |

## When to use it
- Repeatedly taking the smallest/largest item while new items keep arriving:
  Dijkstra, Prim, event simulation, task scheduling, merging k sorted lists, top-k.
- Heap sort is "heapify, then pop n times" (see the sorting lesson).
- Not for searching an arbitrary value (O(n)) or iterating in order (use a balanced tree).

## API

| Method | Returns | Errors |
|---|---|---|
| `new BinaryMinHeap()`, `new BinaryMaxHeap()`, `new BinaryHeap(compare)` | heap | `TypeError` without a comparator |
| `push(x)` | `undefined` | |
| `pop()`, `peek()` | first value in heap order | `EmptyCollectionError` when empty |
| `heapify(list)` | `undefined` (replaces the contents; `list` is copied) | |
| `drain()` | all values in pop order (`[]` when empty) | |
| `size()`, `isEmpty()` | number, boolean | |
| `PriorityQueue#push(priority, value)` | `undefined` | |
| `PriorityQueue#pop()`, `peek()` | `[priority, value]` | `EmptyCollectionError` when empty |
| `PriorityQueue#drain()` | `[[priority, value], ...]` | |

## Usage

```js
import { BinaryMinHeap, PriorityQueue } from './index.js';

const heap = new BinaryMinHeap();
heap.heapify([5, 3, 8, 1]);
heap.pop();          // 1
heap.push(0);
heap.drain();        // [0, 3, 5, 8]

const jobs = new PriorityQueue();
jobs.push(2, 'write');
jobs.push(1, 'plan');
jobs.push(2, 'test');
jobs.drain();        // [[1, 'plan'], [2, 'write'], [2, 'test']]  (equal priorities: FIFO)
```

## Common mistakes
- **Popping the last element**: moving "the last element" to the root when it IS the root resurrects it.
- **Sifting down toward the wrong child**: always swap with the child that should come first,
  otherwise the larger child ends up above the smaller one.
- Building by n pushes (O(n log n)) when `heapify` (O(n)) would do.
- Expecting a heap to be stable: equal priorities need a sequence number.
- Off-by-one parent formula: it is `(i - 1) >> 1` for a 0-based array.

## How to run
`binary-heap.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.
The same demo also exercises `PriorityQueue`.

```bash
cd dsa/nodejs
node datastructures/heap/binary-heap.js
```

## Related lessons
- [`../../algorithms/sorting/heapsort`](../../algorithms/sorting/heapsort/README.md): the same sift-down, in place.
- [`../../algorithms/shortestpath/dijkstra`](../../algorithms/shortestpath/dijkstra/README.md): a priority queue in action.
- [`../binarytree`](../binarytree/README.md): the tree shape a heap lives in.
- Regression bugs: `tests/regression/datastructures-heap-bugs.test.js`.
