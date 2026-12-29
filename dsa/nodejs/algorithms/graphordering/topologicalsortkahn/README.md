# Topological sort (Kahn's algorithm)

Order the vertices of a directed acyclic graph so that every edge `u -> v` has
`u` before `v`. Kahn's algorithm repeatedly removes a vertex with no remaining
incoming edges.

File: [`topological-sort-kahn.js`](topological-sort-kahn.js) ·
API: `topologicalSortKahn(n, edges)` → an order, or `[]` if there is a cycle (edges are always directed)

## How it works
1. Compute every vertex's in-degree.
2. Seed a FIFO queue (the tutorial [`Queue`](../../../datastructures/queue/README.md)) with
   all in-degree-0 vertices in **ascending id**; this makes the output deterministic.
3. Dequeue `u`, append it to the order, and decrement the in-degree of each successor;
   enqueue any successor that reaches 0.
4. If fewer than `n` vertices were output, the rest lie on a cycle or behind one (reachable
   from it): return `[]`.

## Complexity
Time O(V + E), space O(V + E).

## When to use it
- Build systems, task scheduling, course prerequisites, spreadsheet recalculation order.
- Detecting whether a dependency graph has a cycle.

## Usage
```js
import { topologicalSortKahn } from './topological-sort-kahn.js';

topologicalSortKahn(6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]);   // [4, 5, 2, 0, 3, 1]
topologicalSortKahn(2, [[0, 1], [1, 0]]);                                    // [] (cycle)
```

## Common mistakes
- Returning a partial order on a cyclic graph instead of signalling the cycle.
- Seeding the queue in arbitrary order (e.g. from a `Set` of unknown order): valid but not reproducible.
- Using a stack instead of a queue: still a valid order, but not the one the shared fixtures expect.

## How to run
`topological-sort-kahn.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js
```
