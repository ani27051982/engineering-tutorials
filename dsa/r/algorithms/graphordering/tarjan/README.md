# Tarjan's algorithm (R)

File: [`tarjan.R`](tarjan.R) · function `tarjan(n, edges)`

## What it is
Strongly connected components (groups of vertices that can all reach each
other) in ONE depth-first search, using discovery indexes and "low-links".

## How it works
Each vertex u gets `index[u]` (its discovery time) and `low[u]`, the smallest
index reachable from u's DFS subtree using tree edges plus at most one edge
to a vertex still on the component stack. Every visited vertex is pushed on
that stack.
1. Visit u: `index[u] = low[u] = counter++`, push u, mark it on the stack.
2. For each edge u -> v:
   * v not visited: visit v; when it returns, `low[u] = min(low[u], low[v])`;
   * v on the stack: `low[u] = min(low[u], index[v])`;
   * v visited and off the stack: ignore (its SCC is already complete).
3. When u finishes and `low[u] == index[u]`, u is the root of an SCC: pop the
   stack down to u; those vertices are one component.
4. Start from every unvisited vertex 0..n-1; normalise the result like Kosaraju.

The DFS is iterative: "when v returns" is the moment v's frame is popped,
and the frame below it is v's parent, which then takes `min(low)`.

## Complexity
| Time | Extra space |
|---|---|
| O(V + E) | O(V) besides the adjacency lists |

## When to use it
The same problems as Kosaraju (condensation, 2-SAT, cycle groups) with one
pass and no transposed graph; also the basis of algorithms for bridges and
articulation points.

## API
`tarjan(n, edges)`: list of integer vectors (normalised; `list()` for
n = 0), identical to `kosaraju(n, edges)`. A self-loop does not merge
anything. Edges are directed; weights are ignored. Invalid graph →
`tutorial_error`.

## Usage
```r
source("load_all.R")
tarjan(4, list(c(0, 1), c(1, 0), c(2, 3), c(3, 2), c(2, 0)))   # list(c(0, 1), c(2, 3))
```

## Common mistakes
* Updating `low[u]` from a visited vertex that is NO LONGER on the stack: it
  glues u to a finished component
  (`tarjan_low_link_uses_vertices_not_on_stack`).
* Using `low[v]` instead of `index[v]` for a back edge: works for SCCs but
  breaks the bridge/articulation-point variants, so learn the classic form.
* Forgetting to clear the on-stack flag when popping a component.

## How to run
[`tarjan.R`](tarjan.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphordering/tarjan/tarjan.R
```

## Related lessons
[kosaraju](../kosaraju/README.md), [topologicalsortdfs](../topologicalsortdfs/README.md)
(Tarjan emits SCCs in reverse topological order of the component graph).
