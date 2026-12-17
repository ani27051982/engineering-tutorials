# Kruskal's algorithm

A minimum spanning tree (MST) connects every vertex of a weighted undirected
graph using the least total edge weight. Kruskal builds it greedily: look at
the edges from cheapest to most expensive and keep each one that does not close
a cycle.

File: [`kruskal.js`](kruskal.js) · API: `kruskal(n, edges)` → accepted edges `[u, v, w]` in acceptance order

## How it works
1. Fill in missing weights (1) and **stably** sort the edges by weight
   ([merge sort](../../sorting/mergesort/README.md)): equal weights keep their input order.
2. Union-find ([`graphutil/union-find.js`](../../graphutil/union-find.js)) starts with every vertex in its own set.
3. For each edge in sorted order: if `union(u, v)` merges two different sets, accept the edge;
   otherwise both ends are already connected and the edge would close a cycle (self-loops included).
4. The accepted edges form a minimum spanning **forest**: `n - components` edges, one tree per component.

```
edges [0,1,2] [0,3,6] [1,2,3] [1,3,8] [1,4,5] [2,4,7] [3,4,9]
sorted: 2 3 5 6 7 8 9 → accept 0-1, 1-2, 1-4, 0-3; reject 2-4 (cycle), 1-3, 3-4 → total 16
```

Why greedy works (cut property): for any split of the vertices into two groups, the cheapest edge
crossing the split belongs to some MST. Each accepted edge is the cheapest edge leaving the tree it joins.

## Complexity
| Time | Space |
|---|---|
| O(E log E) for the sort; union-find adds O(E α(V)) | O(V + E) |

## When to use it
- Sparse graphs, or edges already sorted / arriving as a list.
- Clustering (stop before the last k - 1 merges to get k clusters), network design.
- Dense graphs given as adjacency: [Prim](../prim/README.md) avoids sorting all E edges.

## Usage
```js
import { kruskal } from './kruskal.js';

kruskal(4, [[0, 1, 1], [1, 2, 1], [2, 3, 1], [3, 0, 1]]);
// [[0, 1, 1], [1, 2, 1], [2, 3, 1]]   (ties keep input order)
kruskal(4, [[0, 1, 3], [2, 3, 1]]);   // [[2, 3, 1], [0, 1, 3]]  (a forest of 2 trees)
```

## Common mistakes
- An unstable sort: with equal weights the chosen edges (and their order) change from run to run.
- Checking "both endpoints already in the tree" instead of "same set": two separate trees can each
  contain one endpoint, and that edge is exactly the one you need.
- Union-find without union by rank or path compression: still correct, but O(V) per find in the worst case.
- Accepting a (negative) self-loop: it never connects anything.

## How to run
`kruskal.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/minimumspanningtree/kruskal/kruskal.js
```

## Related lessons
[prim](../prim/README.md) (same total weight) · [connectedcomponents](../../graphtraversal/connectedcomponents/README.md) ·
[cycledetection](../../graphtraversal/cycledetection/README.md)
