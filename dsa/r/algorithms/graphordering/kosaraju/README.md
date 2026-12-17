# Kosaraju's algorithm (R)

File: [`kosaraju.R`](kosaraju.R) · function `kosaraju(n, edges)`

## What it is
A **strongly connected component** (SCC) of a directed graph is a maximal
group of vertices that can all reach each other. Kosaraju finds every SCC
with two depth-first passes: one on the graph, one on its transpose.

## How it works
1. **Pass 1:** DFS over vertices 0..n-1 on the original graph; record each
   vertex when it FINISHES.
2. **Transpose:** reverse every edge.
3. **Pass 2:** take vertices in DECREASING finish time; each one not yet
   assigned starts a DFS on the transposed graph, and everything that DFS
   reaches (and is unassigned) is one SCC.
4. Normalise: sort each SCC, order the SCCs by their smallest vertex.

Why it works: the vertex that finishes last lies in a "source" component of
the graph of components. In the transpose that component is a sink, so the
second DFS cannot leak out of it; components already assigned block the way
into the others. Both passes are iterative (explicit frames).

## Complexity
| Time | Extra space |
|---|---|
| O(V + E) | O(V + E) (the transposed graph) |

## When to use it
Condensing a directed graph into a DAG of components (2-SAT, dependency
cycles, finding groups of mutually linked web pages). Simple to get right;
Tarjan does the same in one pass without building the transpose.

## API
`kosaraju(n, edges)`: list of integer vectors (normalised; `list()` for
n = 0). A self-loop does not merge anything. Edges are directed; weights are
ignored. Invalid graph → `tutorial_error`.

## Usage
```r
source("load_all.R")
edges <- list(c(0, 1), c(1, 2), c(2, 0), c(2, 3), c(3, 4), c(4, 5), c(5, 3), c(6, 5), c(6, 7), c(7, 6))
kosaraju(8, edges)   # list(c(0, 1, 2), c(3, 4, 5), c(6, 7))
```

## Common mistakes
* Running the second pass on the ORIGINAL graph: components merge
  (`kosaraju_second_pass_on_original_graph`).
* Using increasing instead of decreasing finish time in pass 2.
* Recursive DFS in R on large graphs: "evaluation nested too deeply".

## How to run
[`kosaraju.R`](kosaraju.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphordering/kosaraju/kosaraju.R
```

## Related lessons
[tarjan](../tarjan/README.md), [dfs](../../graphtraversal/dfs/README.md),
[connectedcomponents](../../graphtraversal/connectedcomponents/README.md) (the undirected counterpart).
