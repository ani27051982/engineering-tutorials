# Connected components (R)

File: [`connected_components.R`](connected_components.R) · function `connected_components(n, edges)`

## What it is
Split the vertices of an undirected graph into groups that can reach each
other. Isolated vertices are groups of one.

## How it works
1. Scan the vertices 0, 1, ..., n-1.
2. Each vertex not seen yet starts a new component: BFS from it with the
   tutorial `Queue`, marking vertices when they are enqueued, and collect
   everything it reaches.
3. **Normalise** the answer: sort each component, order the components by
   their smallest vertex. Because the outer scan is ascending, every
   component already starts at its smallest vertex.

Edges are always treated as undirected (for directed graphs, see
"strongly connected components" in [kosaraju](../../graphordering/kosaraju/README.md)).

## Complexity
| Time | Extra space |
|---|---|
| O(V + E) (+ sorting inside components) | O(V) |

## When to use it
Counting islands or clusters, checking that a network is connected, grouping
duplicates linked by "same as" edges. With edges arriving over time, union-find
does the same job incrementally.

## API
`connected_components(n, edges)`: a list of integer vectors (normalised;
`list()` for n = 0). Weights are ignored. Invalid graph → `tutorial_error`.

## Usage
```r
source("load_all.R")
connected_components(5, list(c(4, 3), c(1, 0)))   # list(c(0, 1), 2, c(3, 4))
```

## Common mistakes
* Forgetting isolated vertices (they are components too).
* Treating the edges as directed: 0 -> 1 and 2 -> 1 would look like three
  components.
* Growing each component with `c(members, u)`: O(size²) in R. Fill a
  preallocated buffer.

## How to run
[`connected_components.R`](connected_components.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphtraversal/connectedcomponents/connected_components.R
```

## Related lessons
[bfs](../bfs/README.md), [bipartitecheck](../bipartitecheck/README.md),
[kosaraju](../../graphordering/kosaraju/README.md), [kruskal](../../minimumspanningtree/kruskal/README.md).
