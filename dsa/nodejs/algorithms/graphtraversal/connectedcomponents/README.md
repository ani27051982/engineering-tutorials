# Connected components

Split an undirected graph into its connected pieces: two vertices are in the
same component exactly when a path joins them.

File: [`connected-components.js`](connected-components.js) · API: `connectedComponents(n, edges)` → normalised list of components

## How it works
1. Build undirected adjacency lists (edges are always read as undirected here).
2. For `start = 0 .. n-1`: if `start` is unvisited, BFS from it (with the tutorial queue);
   every vertex the BFS reaches forms one component.
3. Normalise: sort each component ascending. The components already come out ordered by
   their smallest vertex, because each BFS starts at the smallest unvisited vertex, which is
   the smallest vertex of its component.

```
n = 6, edges [[4, 5], [0, 1], [2, 1]]  →  [[0, 1, 2], [3], [4, 5]]
```

## Complexity
| Time | Space |
|---|---|
| O(V + E) traversal + O(V log V) sorting members | O(V + E) |

## When to use it
- Counting islands/clusters, checking connectivity, grouping friends of friends.
- On a growing edge list (edges added over time) union-find answers "same component?" faster.
- For DIRECTED graphs you usually want strongly connected components instead
  ([kosaraju](../../graphordering/kosaraju/README.md), [tarjan](../../graphordering/tarjan/README.md)).

## Usage
```js
import { connectedComponents } from './connected-components.js';

connectedComponents(6, [[4, 5], [0, 1], [2, 1]]);  // [[0, 1, 2], [3], [4, 5]]
connectedComponents(0, []);                        // []
```

## Common mistakes
- Forgetting isolated vertices (no edges): they are singleton components.
- Treating edges as directed: `[[1, 0]]` would then put 0 and 1 in different components when started from 0.
- Comparing results without normalising: BFS and DFS discover members in different orders.

## How to run
`connected-components.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphtraversal/connectedcomponents/connected-components.js
```

## Related lessons
[bfs](../bfs/README.md) · [bipartitecheck](../bipartitecheck/README.md) ·
[kruskal](../../minimumspanningtree/kruskal/README.md) (union-find)
