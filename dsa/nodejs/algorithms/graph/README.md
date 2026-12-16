# Graphs

`Graph(n, directed = false)` stores vertices `0 .. n-1` as **adjacency lists**
of `{ to, weight }` kept in insertion order. An undirected edge is appended to
both endpoint lists when added. Because every language in this repo follows the
same rule, traversal orders are identical everywhere.

Files: [`graph.js`](graph.js), [`min-heap.js`](min-heap.js) (the priority queue for Dijkstra).

## Algorithms

| Method | What | Time | Space |
|---|---|---|---|
| `bfs(s)` | visit order by hop distance, using the tutorial **Queue** | O(V + E) | O(V) |
| `dfs(s)` | recursive pre-order, neighbours in adjacency order | O(V + E) | O(V) recursion |
| `dijkstra(s)` | shortest distances, `-1` if unreachable; binary heap | O((V + E) log V) | O(V + E) |
| `topologicalSort()` | Kahn's algorithm, FIFO queue seeded in ascending id; `[]` on a cycle | O(V + E) | O(V) |

Other API: `addEdge(u, v, w = 1)`, `Graph.fromEdges(n, [[u, v, w?], ...], directed)`,
`neighbors(u)`, `vertexCount()`, `isDirected()`. Invalid vertex ids throw `RangeError`.
`dijkstra` throws `RangeError` if any weight is negative; `topologicalSort` throws
`TypeError` on an undirected graph.

## When to use which
- Fewest hops / unweighted shortest path, level order: BFS.
- Reachability, cycle detection, connected components, backtracking: DFS.
- Weighted shortest path with non-negative weights: Dijkstra (negative weights need Bellman-Ford).
- Ordering tasks with dependencies (build systems, course schedules): topological sort.

## Usage

```js
import { Graph } from './graph.js';

const g = Graph.fromEdges(4, [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1]], true);
g.bfs(0);             // [0, 1, 2, 3]
g.dijkstra(0);        // [0, 3, 1, 4]
g.topologicalSort();  // [0, 2, 1, 3]
```

## Common mistakes
- Marking a vertex seen when it is *dequeued* in BFS: it can be enqueued many times.
- Using `Array#shift()` as the BFS queue: O(n) per dequeue on large graphs.
- Forgetting to add undirected edges in both directions.
- In Dijkstra with lazy deletion, not skipping stale heap entries (`if (done[u]) continue`).
- Recursive DFS on a path of more than ~10,000 vertices overflows Node's call stack;
  switch to an explicit stack that pushes neighbours in reverse order for large graphs.
