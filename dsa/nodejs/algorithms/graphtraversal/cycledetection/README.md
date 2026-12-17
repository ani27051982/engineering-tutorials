# Cycle detection

Does a graph contain a cycle? The answer decides whether a task graph can be
scheduled (directed) or whether an undirected graph is a forest. Directed and
undirected graphs need different checks, and multigraphs (parallel edges,
self-loops) are where naive versions go wrong.

File: [`has-cycle.js`](has-cycle.js) · API: `hasCycle(n, edges, directed)` → boolean

## How it works
**Directed: three colours.**
1. Every vertex starts WHITE. DFS from each still-white vertex 0..n-1.
2. Entering u paints it GREY (it is on the current DFS path); leaving paints it BLACK.
3. An edge to a GREY vertex goes back up the current path: **cycle**. An edge to a
   BLACK vertex only reaches something already fully explored: no cycle there.

```
diamond 0→1→3, 0→2→3: when 0→2→3 reaches 3, 3 is BLACK → not a cycle
0→1→2→0: 2→0 reaches 0 while it is GREY → cycle
```

**Undirected: skip the edge you came by.**
1. DFS from each unvisited vertex, remembering the INDEX of the edge used to arrive.
2. Every other edge that reaches an already visited vertex closes a cycle.
3. A self-loop is a cycle; two parallel edges `u–v` are a cycle of length 2; one edge is not.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists + recursion up to V deep) |

## When to use it
- Before a topological sort or a build/dependency order: a directed cycle means "impossible".
- Checking that an undirected graph is a tree/forest (no cycle, and E = V - components).
- Union-find over the edge list gives the same undirected answer (cycle iff an edge joins two
  vertices already in one set) and is the usual choice when edges arrive one by one.

## Usage
```js
import { hasCycle } from './has-cycle.js';

hasCycle(4, [[0, 1], [0, 2], [1, 3], [2, 3]], true);  // false (diamond)
hasCycle(3, [[0, 1], [1, 2], [2, 0]], true);          // true
hasCycle(2, [[0, 1], [0, 1]], false);                 // true (parallel edges)
hasCycle(2, [[0, 1]], false);                         // false
```

## Common mistakes
- Directed graphs with a single `visited` flag: every vertex reached twice (a diamond, a cross edge
  to a finished vertex) looks like a cycle. You need GREY vs BLACK.
- Undirected graphs that ignore every edge back to the PARENT VERTEX: parallel edges are missed.
- Undirected graphs that ignore nothing: the edge you just walked looks like a cycle of length 2.
- Starting only from vertex 0: a cycle in another component (or unreachable from 0) is missed.

## How to run
`has-cycle.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphtraversal/cycledetection/has-cycle.js
```

## Related lessons
[dfs](../dfs/README.md) · [topologicalsortdfs](../../graphordering/topologicalsortdfs/README.md)
(same GREY test) · [kruskal](../../minimumspanningtree/kruskal/README.md) (union-find rejects cycle edges)
