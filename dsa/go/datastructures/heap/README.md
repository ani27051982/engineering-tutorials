# Binary heaps and priority queue (Go)

Package `tutorials/dsa/datastructures/heap`: `heap.go` (the shared engine),
`min_max_heap.go` (`MinHeap`, `MaxHeap`), `priority_queue.go`
(`PriorityQueue`).

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/heap/demo
```

## What it is

A **binary heap** is a complete binary tree stored level by level in a
slice, with the **heap property**: every parent comes out no later than its
children. In a min-heap the smallest element is therefore always at index 0.

```
        1               index:  0  1  2  3  4  5
      /   \             items: [1, 3, 2, 7, 4, 5]
     3     2
    / \   /             children of i: 2i+1, 2i+2
   7   4 5              parent of i:   (i-1)/2
```

* `MinHeap[T]` pops the smallest element first, `MaxHeap[T]` the largest.
* `PriorityQueue[V]` pops the lowest `Priority` first and is **FIFO among
  equal priorities**.

## How it works

* **Push**: append at the end (the next free leaf), then **sift up**: swap
  with the parent while the new element must come out first.
* **Pop**: take the root, move the last element to the root, shrink the
  slice, then **sift down**: swap with the child that must come out first
  (the smaller child of a min-heap) until neither child beats it. If the root
  was the only element there is nothing to sift.
* **Heapify** (build from a slice in O(n)): sift down every internal node
  from the last one (`n/2-1`) back to the root. Most nodes sit near the
  bottom and move at most a level or two, so the total work is O(n), not the
  O(n log n) of n pushes.
* **Stable priority queue**: a heap is not stable; swaps move elements past
  equal ones. Each push gets a sequence number from a per-queue counter, and
  entries are ordered by `(priority, sequence)`. No two entries tie, so equal
  priorities come out in insertion order.

## Complexity

| Operation | Time |
|---|---|
| `Push`, `Pop` | O(log n) |
| `Peek`, `Size`, `IsEmpty` | O(1) |
| `Heapify` | O(n) |
| `Drain` | O(n log n) |

Space: O(n), no pointers.

## When to use it

* Repeatedly taking the smallest / largest / most urgent item while new
  items arrive: Dijkstra's and Prim's algorithms, event simulation, job
  schedulers, merging k sorted lists, "top k" queries (a size-k heap).
* Heap sort (`algorithms/sorting/heapsort`) is `Heapify` + `Drain`.
* Not for searching for an arbitrary element (O(n)) or for sorted iteration
  without consuming the heap: use a balanced tree instead.
* In production Go code, `container/heap` provides the same algorithm through
  an interface.

## API

```go
var ErrEmpty

func NewMin[T cmp.Ordered]() *MinHeap[T]
func NewMax[T cmp.Ordered]() *MaxHeap[T]
// both:
Push(x T)
Pop() (T, error)      // ErrEmpty
Peek() (T, error)
Heapify(xs []T)       // replaces the contents with a copy of xs
Drain() []T           // pops everything, in pop order
Size() int
IsEmpty() bool

type Item[V any] struct { Priority int; Value V }
func NewPriorityQueue[V any]() *PriorityQueue[V]
(q) Push(priority int, value V)
(q) Pop() (Item[V], error)
(q) Peek() (Item[V], error)
(q) Drain() []Item[V]
(q) Size() int
(q) IsEmpty() bool
```

## Usage

```go
tasks := heap.NewPriorityQueue[string]()
tasks.Push(2, "write")
tasks.Push(1, "plan")
tasks.Push(2, "review")
fmt.Println(tasks.Drain()) // [{1 plan} {2 write} {2 review}]
```

## Common mistakes

* **Sifting down towards the wrong child.** Swap with the child that must
  come out first (smaller for a min-heap, larger for a max-heap), or the
  other child ends up above its sibling.
* **Popping the last element and then sifting** the stale root that was just
  removed.
* **Off-by-one parent/child formulas** (`2i` and `2i+1` belong to 1-based
  heaps).
* **Expecting a heap to be stable.** Add a sequence number.
* **Building by n pushes** when you have all the data: heapify is O(n).
* **Heapify that keeps the caller's slice**: later changes to the slice
  would corrupt the heap; it copies.

## Related lessons

* `algorithms/sorting/heapsort`: the same sift-down, in place.
* `algorithms/shortestpath/dijkstra`, `algorithms/minimumspanningtree/prim`:
  priority-queue algorithms.
* `datastructures/balancedtree`: ordered sets when you need more than the
  minimum.
