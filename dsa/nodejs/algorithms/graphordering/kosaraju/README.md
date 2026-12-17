# Kosaraju's algorithm (strongly connected components)

In a directed graph, a strongly connected component (SCC) is a maximal group of
vertices that can all reach each other. Kosaraju finds them with two simple
depth-first searches, one on the graph and one on its transpose.

File: [`kosaraju.js`](kosaraju.js) · API: `kosaraju(n, edges)` → normalised SCCs (each sorted, ordered by smallest vertex)

## How it works
1. **Pass 1**: DFS from every unvisited vertex 0..n-1; append each vertex to `finishOrder` when it finishes.
2. Build the **transposed** graph (every edge reversed).
3. **Pass 2**: walk `finishOrder` from last to first; from each unassigned vertex, DFS in the
   transposed graph over unassigned vertices. Everything reached is one SCC.
4. Normalise: sort each SCC, order SCCs by smallest vertex.

Why: the last vertex to finish is in a "source" SCC (nothing from other SCCs points into it).
Reversing the edges turns it into a sink, so the pass-2 DFS cannot escape it and collects
exactly that SCC. The next-latest unassigned finisher then starts the next SCC, and so on.

```
0→1→2→0, 2→3, 3→4→5→3, 6→5, 6↔7  →  [[0, 1, 2], [3, 4, 5], [6, 7]]
```

## Complexity
| Time | Space |
|---|---|
| O(V + E) (two DFS passes + building the transpose) | O(V + E) |

## When to use it
- Condensing a directed graph into a DAG of SCCs (then topological-sort the DAG).
- 2-SAT, finding "mutually dependent" modules, cycles of accounts.
- [Tarjan](../tarjan/README.md) does it in one pass without the transpose; Kosaraju is easier to remember and explain.

## Usage
```js
import { kosaraju } from './kosaraju.js';

kosaraju(3, [[0, 1], [1, 2]]);           // [[0], [1], [2]] (a DAG: all singletons)
kosaraju(3, [[0, 1], [1, 2], [2, 0]]);   // [[0, 1, 2]]
kosaraju(1, [[0, 0]]);                   // [[0]] (a self-loop merges nothing)
```

## Common mistakes
- Running pass 2 on the ORIGINAL graph: the DFS leaks from one SCC into the SCCs it points to.
- Taking pass-2 starts in increasing finish time (or plain vertex order).
- Recording discovery order instead of finish order in pass 1.

## How to run
`kosaraju.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphordering/kosaraju/kosaraju.js
```

## Related lessons
[tarjan](../tarjan/README.md) (same output) · [topologicalsortdfs](../topologicalsortdfs/README.md) (finish order) ·
[connectedcomponents](../../graphtraversal/connectedcomponents/README.md) (the undirected version)
