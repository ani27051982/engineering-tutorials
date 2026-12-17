# Heap (`MinHeap<T>`, `MaxHeap<T>`, `StablePriorityQueue<V>`)

A binary heap is a complete binary tree stored in an array in which every parent comes before
its children (≤ for a min-heap, ≥ for a max-heap). The root is therefore the minimum (maximum),
while siblings stay unordered, and that partial order is cheap to maintain: O(log n) per push
and pop. It is the standard implementation of a **priority queue**.

```
min-heap as a tree          as an array (children of i at 2i+1, 2i+2; parent at (i-1)/2)
        1
      /   \                 index: 0  1  2  3  4  5
     3     2                value: 1  3  2  7  4  5
    / \   /
   7   4 5
```

`StablePriorityQueue<V>` holds `(priority, value)` pairs, smallest priority first, and is
**FIFO among equal priorities**: each push gets a sequence number from a per-queue counter, and
entries are ordered by `(priority, sequence)`. A plain heap is not stable.

## How it works
- **push**: append at the end (the next free leaf), then **sift up**: swap with the parent while
  it comes first. At most one swap per level.
- **pop**: remember the root, move the last leaf to the root, then **sift down**: swap with the
  child that comes first (the smaller one in a min-heap) until neither child does. With one
  element, removing it *is* the pop.
- **heapify(list)** (bottom-up, Floyd): the leaves are already heaps; sift down every internal
  node from index `n/2 - 1` back to 0. Most nodes are near the bottom and move little, so the
  total is O(n), better than n pushes.
- **drain**: pop until empty, which yields the elements in sorted order (that is heap sort).

## Complexity
| Operation | Time |
|---|---|
| `push`, `pop` | O(log n) |
| `peek`, `size`, `isEmpty` | O(1) |
| `heapify` | O(n) |
| `drain` | O(n log n) |
| Space | O(n) |

## When to use it
- Repeatedly taking the smallest/largest item while new ones arrive: Dijkstra, Prim, event
  simulation, job scheduling, merging k sorted lists, "top k" queries (a size-k heap).
- Not for searching an arbitrary element (O(n)) or ordered iteration without destroying the heap;
  use a balanced tree for that. In production use `java.util.PriorityQueue` (also unstable: add a
  sequence number if ties must be FIFO).

## API
| Class | Methods |
|---|---|
| `MinHeap<T>` / `MaxHeap<T>` | `push(x)`, `pop()`, `peek()` (`NoSuchElementException` when empty), `heapify(list)` (replaces contents), `drain()`, `size()`, `isEmpty()` |
| `StablePriorityQueue<V>` | `push(priority, value)`, `pop()` / `peek()` return `Item(priority, value)`, `drain()`, `size()`, `isEmpty()` |

## Usage
```java
MinHeap<Integer> h = new MinHeap<>();
h.heapify(List.of(5, 3, 8, 1));
h.pop();                 // 1
h.push(0);
h.drain();               // [0, 3, 5, 8]

StablePriorityQueue<String> jobs = new StablePriorityQueue<>();
jobs.push(2, "email");
jobs.push(1, "deploy");
jobs.push(2, "report");
jobs.pop().value();      // "deploy", then "email", then "report" (FIFO among priority 2)
```

## Common mistakes
- Sifting down by swapping with the *left* child (or the first child that beats the parent)
  instead of the child that comes first: the invariant breaks between siblings.
- Popping the last element by copying it to the root and sifting a stale value.
- Off-by-one child/parent formulas (`2i`, `i/2` are for 1-based arrays).
- Building with n pushes when the data is known up front (heapify is O(n)).
- Expecting equal priorities to come out in insertion order from a plain heap.

## How to run
`MinHeap` has a `main` that demonstrates this lesson (it covers `MaxHeap` and
`StablePriorityQueue` too) and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.heap.MinHeap
# or, without make:
mvn -q compile && java -cp target/classes datastructures.heap.MinHeap
```

## Related lessons
[heapsort](../../algorithms/sorting/heapsort/README.md) (the same sift-down, in place),
[dijkstra](../../algorithms/shortestpath/dijkstra/README.md) (a priority queue user),
[balancedtree](../balancedtree/README.md) (fully ordered alternative).
