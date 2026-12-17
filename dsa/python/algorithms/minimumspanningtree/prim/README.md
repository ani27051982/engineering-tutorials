# Prim's algorithm

## What it is
A minimum spanning **forest** grown one tree at a time: start at a vertex and
repeatedly add the cheapest edge that leaves the tree.

```python
prim(n: int, edges: Iterable[Edge]) -> list[list[int]]   # [u, v, w] with u already in the tree
```

Undirected edges; a missing weight is 1; negative weights are fine; self-loops
are never chosen. A disconnected graph gives a forest, exactly like Kruskal.

## How it works (lazy Prim, binary heap)
1. Start a tree at the smallest vertex not yet in the forest (vertex 0 first);
   push all its edges `(w, counter, u, v)` on a min-heap (`heapq`).
2. Pop the cheapest edge. If `v` is already in the forest the entry is **stale**
   (`v` joined through a cheaper edge meanwhile): skip it.
3. Otherwise record `[u, v, w]`, add `v`, and push `v`'s edges to vertices
   outside the forest.
4. When the heap is empty this tree spans its component; restart at step 1.

"Lazy" means keys are never decreased inside the heap; duplicates are pushed
and stale ones discarded on pop. The counter only keeps heap entries comparable.

## Complexity
| Time | Space |
|---|---|
| O(E log E) | O(V + E) |

With a decrease-key heap (eager Prim) it is O(E log V); with a plain array
O(V²), which is best for very dense graphs.

## When to use it
* Dense graphs or graphs already stored as adjacency lists.
* When the MST is unique, Prim and Kruskal return the same edge set; when it is
  not, they may pick different trees of the **same total weight**.

## Usage
```python
from algorithms.minimumspanningtree.prim import prim

edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]]
assert sum(w for _, _, w in prim(5, edges)) == 16
assert prim(3, [[0, 2, 10], [0, 1, 1], [1, 2, 1]]) == [[0, 1, 1], [1, 2, 1]]
```

## Common mistakes
* No stale-entry check: a vertex is added twice and the "tree" gets a cycle.
* Only growing from vertex 0: other components are silently dropped.
* Marking a vertex as in the tree when its edge is pushed instead of popped.

## How to run
Run the demo in `main()` at the end of `prim.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.minimumspanningtree.prim.prim
```

## Related lessons
[kruskal](../kruskal/README.md), [dijkstra](../../shortestpath/dijkstra/README.md) (same heap pattern).
