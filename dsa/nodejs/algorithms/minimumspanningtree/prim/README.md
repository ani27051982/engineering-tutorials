# Prim's algorithm

Grow a minimum spanning tree from one vertex, always adding the cheapest edge
that leaves the tree, like Dijkstra but keyed by the single edge weight instead
of the distance from the start.

File: [`prim.js`](prim.js) · API: `prim(n, edges)` → chosen edges `[u, v, w]`, `u` already in the tree

## How it works (lazy version)
1. Start at vertex 0: mark it in the tree, push all its edges into a min-heap keyed by weight.
2. Pop the cheapest edge `u → v`. If `v` is already in the tree, the entry is **stale** (v joined
   through a cheaper edge since it was pushed): skip it. Otherwise add `[u, v, w]` to the result,
   mark `v`, and push `v`'s edges to vertices not yet in the tree.
3. When the heap is empty, the tree spans one component. Restart from the smallest vertex not yet
   in the forest, so disconnected graphs give a minimum spanning forest.

```
square 0-1 (1), 1-2 (1), 2-3 (1), 3-0 (1): any 3 of the 4 edges, total 3
```

## Complexity
| Version | Time | Space |
|---|---|---|
| Lazy, binary heap (this lesson) | O(E log E) | O(V + E) |
| Eager, indexed heap with decrease-key | O(E log V) | O(V) heap |
| Array instead of heap (dense graphs) | O(V^2) | O(V) |

## When to use it
- Dense graphs or graphs stored as adjacency lists/matrices (no global edge sort).
- When you need the tree to grow from a chosen root.
- Edge lists that are already sorted, or forests with many components: Kruskal is simpler.

## Usage
```js
import { prim } from './prim.js';

prim(3, [[0, 1, 4], [1, 2, 1], [0, 2, 2]]);   // [[0, 2, 2], [2, 1, 1]]  total 3
prim(2, [[0, 0, -5], [0, 1, 1]]);             // [[0, 1, 1]]  (self-loop never chosen)
```

## Common mistakes
- No stale-entry check on pop: a vertex is added twice, giving too many edges and a cycle.
- Growing only from vertex 0: a disconnected graph's other components are silently dropped.
- Comparing two MSTs edge by edge: with equal weights several MSTs exist; compare total weight and
  edge count (and the normalised edge set only when the MST is unique).

## How to run
`prim.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/minimumspanningtree/prim/prim.js
```

## Related lessons
[kruskal](../kruskal/README.md) · [dijkstra](../../shortestpath/dijkstra/README.md) (same heap pattern) ·
[graphutil MinHeap](../../graphutil/README.md)
