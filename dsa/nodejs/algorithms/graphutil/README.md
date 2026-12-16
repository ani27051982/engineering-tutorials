# graphutil (support code, not a lesson)

Shared helpers for the graph lessons. Every graph algorithm in this repo takes
**plain inputs**: `n` (vertices `0 .. n-1`), `edges` as `[u, v]` or `[u, v, w]`
(weight defaults to 1), a `directed` flag where it matters and a `source` where
it matters. These helpers turn that into adjacency lists.

| File | Exports | Notes |
|---|---|---|
| [`adjacency.js`](adjacency.js) | `buildAdjacencyList(n, edges, directed = false)`, `inDegrees(n, edges)`, `checkVertex(n, v)`, `checkVertexCount(n)`, `UNREACHABLE` (-1) | lists of `{ to, weight }` in **edge insertion order**; an undirected edge is appended to both endpoints at insertion time; invalid ids throw `RangeError` |
| [`min-heap.js`](min-heap.js) | `MinHeap` (`push(priority, value)`, `pop()`, `peek()`, `size()`) | binary min-heap of `[priority, value]` pairs for Dijkstra, Prim, A*; O(log n) push/pop |
| [`union-find.js`](union-find.js) | `UnionFind` (`find`, `union` → bool, `connected`, `setCount`) | union by rank + path halving, for Kruskal; O(α(n)) amortized |
| [`groups.js`](groups.js) | `normaliseGroups(groups)`, `normaliseEdges(edges)` | canonical forms: components/SCCs (each sorted, groups by first element) and MST edge sets (`[min, max, w]`, sorted) |

`graphutil` is deliberately **not** re-exported from `algorithms/index.js`
(so `MinHeap` and `UnionFind` here can never clash with the heap and disjoint-set lessons in `datastructures/`).
Lessons import it directly, e.g. `import { buildAdjacencyList } from '../../graphutil/adjacency.js';`.

```js
import { buildAdjacencyList } from './adjacency.js';

buildAdjacencyList(3, [[0, 2], [0, 1, 5]]);
// [[{to:2,weight:1},{to:1,weight:5}], [{to:0,weight:5}], [{to:0,weight:1}]]
```

Why insertion order matters: BFS/DFS visit orders depend on neighbour order, and
the shared regression fixtures expect the same order in all six languages.
