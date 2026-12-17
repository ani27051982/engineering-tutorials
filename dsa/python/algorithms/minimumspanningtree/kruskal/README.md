# Kruskal's algorithm

## What it is
A minimum spanning **forest** of an undirected weighted graph: the cheapest set
of edges that connects every vertex to every other vertex in its component,
with no cycle. Kruskal considers edges from cheapest to most expensive.

```python
kruskal(n: int, edges: Iterable[Edge]) -> list[list[int]]   # accepted [u, v, w], in acceptance order
class UnionFind: find(x) -> int, union(a, b) -> bool          # disjoint sets used to reject cycles
```

Weights may be negative; a missing weight is 1; self-loops are never chosen;
parallel edges are allowed. A disconnected graph is not an error: the result
has `n − components` edges.

## How it works
1. Fill in missing weights and sort the edges by weight with a **stable** sort
   (this lesson reuses [merge sort](../../sorting/mergesort/README.md) with
   `key=`), so equal weights keep input order.
2. Start with every vertex in its own union-find set.
3. For each edge in sorted order: if `find(u) != find(v)`, accept it and
   `union(u, v)`; otherwise it would close a cycle, skip it.

Why it is correct (cut property): when an edge is accepted it is the cheapest
edge leaving the tree of one of its endpoints, and the cheapest edge across any
cut belongs to some minimum spanning forest.

**Union-find** keeps one tree per set. *Union by rank* hangs the lower tree under
the higher; *path compression* points every node on a `find` path straight at
the root. Together each operation costs amortised O(α(n)), effectively constant.

## Complexity
| Time | Space |
|---|---|
| O(E log E) (the sort dominates) | O(V + E) |

## When to use it
* Sparse graphs, edges given as a list, or when edges arrive already sorted.
* Clustering: stop early with k components (single-linkage clustering).
* Dense graphs given as adjacency lists: Prim is a natural alternative.

## Usage
```python
from algorithms.minimumspanningtree.kruskal import kruskal

edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]]
assert kruskal(5, edges) == [[0, 1, 2], [1, 2, 3], [1, 4, 5], [0, 3, 6]]
assert kruskal(4, [[0, 1, 1], [2, 3, 1]]) == [[0, 1, 1], [2, 3, 1]]   # a forest
```

## Common mistakes
* An unstable sort: with equal weights a different (equally cheap) tree is chosen,
  and results differ between languages.
* Accepting a negative self-loop because it is "cheap".
* Union-find without rank or compression: still correct, but O(n) per find on chains.
* Stopping after `n − 1` edges on a disconnected graph (there are fewer).

## How to run
Run the demo in `main()` at the end of `kruskal.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.minimumspanningtree.kruskal.kruskal
```

## Related lessons
[prim](../prim/README.md), [disjointset](../../../datastructures/disjointset/) (data structure),
[cycledetection](../../graphtraversal/cycledetection/README.md).
