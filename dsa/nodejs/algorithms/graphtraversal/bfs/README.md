# Breadth-first search (BFS)

Visit the source, then all vertices one edge away, then two edges away, and so
on. A FIFO queue (the tutorial circular-buffer
[`Queue`](../../../datastructures/queue/README.md)) holds the frontier.

File: [`bfs.js`](bfs.js) · API: `bfs(n, edges, directed, source)` → visit order of the vertices reachable from `source`

## How it works
1. Build adjacency lists (edge insertion order) with `graphutil`.
2. Mark `source` seen and enqueue it.
3. While the queue is not empty: dequeue `u`, append it to the order, and for each
   neighbour `v` of `u` (in adjacency order) that is not yet seen, mark it seen and enqueue it.

## Complexity
Time O(V + E), space O(V + E) (adjacency lists, `seen` array and queue).

## When to use it
- Shortest path by **number of edges** in an unweighted graph.
- Level-order processing: "everything within k hops", spreading processes, web crawlers.
- Checking reachability or bipartiteness (two-colouring level by level).

## Usage
```js
import { bfs } from './bfs.js';

bfs(6, [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]], false, 0);   // [0, 1, 2, 3, 4, 5]
bfs(3, [[1, 0], [1, 2]], true, 0);                             // [0] (edges point away)
```

## Common mistakes
- Marking a vertex seen when it is **dequeued** instead of enqueued: it can be queued many times.
- Using `Array#shift()` as the queue: O(n) per dequeue, so O(V^2) on large graphs.
- Forgetting that an undirected edge must appear in both adjacency lists.

## How to run
`bfs.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphtraversal/bfs/bfs.js
```
