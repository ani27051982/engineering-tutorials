# Bipartite check

A graph is bipartite when its vertices split into two sides with every edge
going across, i.e. it can be coloured with two colours so that no edge joins
equal colours. Equivalent: the graph has no odd cycle (and no self-loop).

File: [`bipartite-check.js`](bipartite-check.js) · API: `isBipartite(n, edges)` → boolean,
`bipartiteColoring(n, edges)` → colour 0/1 per vertex, or `[]` if impossible

## How it works
1. Edges are read as undirected. Every vertex starts uncoloured.
2. For each uncoloured `start` in ascending order: colour it 0 and BFS.
3. A neighbour that is uncoloured gets the OPPOSITE colour and is enqueued; a neighbour with the
   SAME colour proves an odd cycle (or a self-loop): return `[]`.
4. Canonical answer: each component's smallest vertex is colour 0. A connected bipartite graph
   has exactly two colourings (swap the colours), so this choice makes the output unique.

```
square 0-1-2-3-0 → [0, 1, 0, 1]      triangle 0-1-2-0 → [] (odd cycle)
```

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) |

## When to use it
- Matching problems (jobs/workers, students/projects) start from a bipartite graph.
- Two-team splits ("no two rivals on the same team"), scheduling with two time slots.
- Checking for odd cycles.

## Usage
```js
import { isBipartite, bipartiteColoring } from './bipartite-check.js';

bipartiteColoring(4, [[0, 1], [1, 2], [2, 3], [3, 0]]);  // [0, 1, 0, 1]
isBipartite(3, [[0, 1], [1, 2], [2, 0]]);                // false
isBipartite(0, []);                                      // true (and the colouring is [])
```

## Common mistakes
- Checking only the component of vertex 0: an odd cycle elsewhere is missed.
- Reading an empty colouring as "not bipartite": for `n = 0` the colouring is `[]` and the graph IS
  bipartite; use `isBipartite` for the yes/no.
- Forgetting that a self-loop makes a graph non-bipartite.

## How to run
`bipartite-check.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/graphtraversal/bipartitecheck/bipartite-check.js
```

## Related lessons
[bfs](../bfs/README.md) · [cycledetection](../cycledetection/README.md) ·
[connectedcomponents](../connectedcomponents/README.md)
