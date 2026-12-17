# Bipartite check (R)

File: [`bipartite.R`](bipartite.R) · functions `is_bipartite(n, edges)`,
`bipartite_coloring(n, edges)`

## What it is
A graph is **bipartite** when its vertices can be split into two sides with
every edge going between the sides, i.e. coloured with 2 colours so that no
edge joins equal colours. That is possible exactly when the graph has no
cycle of odd length (a self-loop is an odd cycle of length 1).

## How it works
1. For each start vertex 0..n-1 not yet coloured (a new component), give it
   colour 0 and BFS from it with the tutorial `Queue`.
2. For an edge u - v: if v has no colour, give it `1 - colour[u]` and enqueue
   it; if v already has the SAME colour as u, the graph is not bipartite.
3. Edges are undirected; every component is checked.

**Canonical colouring.** A connected bipartite graph has exactly two
2-colourings (swap the colours). Giving each component's smallest vertex
colour 0 pins one, so the answer is the same for BFS or DFS and in every
language.

## Complexity
| Time | Extra space |
|---|---|
| O(V + E) | O(V) |

## When to use it
Matching problems (jobs to workers), scheduling with conflicts in two rounds,
detecting odd cycles, checking that a "two teams" assignment is possible.

## API
| Function | Returns |
|---|---|
| `bipartite_coloring(n, edges)` | integer vector of 0/1 per vertex, or `integer(0)` when not bipartite |
| `is_bipartite(n, edges)` | TRUE or FALSE; TRUE for n = 0 |

The empty graph is bipartite but its colouring is also empty, so do not use
`length(bipartite_coloring(...)) > 0` as the yes/no test. Invalid graph →
`tutorial_error`; weights are ignored.

## Usage
```r
source("load_all.R")
bipartite_coloring(4, list(c(0, 1), c(1, 2), c(2, 3), c(3, 0)))   # 0 1 0 1
is_bipartite(3, list(c(0, 1), c(1, 2), c(2, 0)))                  # FALSE
```

## Common mistakes
* Checking only the component of vertex 0
  (`bipartite_check_ignores_other_components`).
* Forgetting that a self-loop makes a graph non-bipartite.
* Returning whatever colouring the traversal produced: correct, but not
  comparable across implementations without the canonical rule.

## How to run
[`bipartite.R`](bipartite.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphtraversal/bipartitecheck/bipartite.R
```

## Related lessons
[bfs](../bfs/README.md), [connectedcomponents](../connectedcomponents/README.md),
[cycledetection](../cycledetection/README.md).
