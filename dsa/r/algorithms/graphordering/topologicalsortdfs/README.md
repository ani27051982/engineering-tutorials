# Topological sort by DFS (R)

File: [`topological_sort_dfs.R`](topological_sort_dfs.R) · function `topological_sort_dfs(n, edges)`

## What it is
A topological order of a directed acyclic graph (DAG) lists every vertex
before all vertices it points to: tasks before the tasks that depend on
them. This version uses depth-first search: list the vertices in REVERSE
order of the moment their DFS finishes.

## How it works
1. Colour every vertex WHITE. For start vertices 0, 1, ..., n-1 (ascending),
   if still white, run DFS from it, neighbours in edge insertion order.
2. Entering u: GREY. An edge to a GREY vertex goes back up the current path:
   a cycle (a self-loop too), so no order exists: return `integer(0)`.
3. When all of u's neighbours are done, u FINISHES: colour it BLACK and
   append it to `post`.
4. Answer: `post` reversed.

Why: for an edge u -> v in a DAG, v always finishes before u (v is either
finished already or explored inside u's DFS), so reversed, u comes first.
The DFS is iterative (explicit frames), so long chains do not hit R's
recursion limit.

## Complexity
| Time | Extra space |
|---|---|
| O(V + E) | O(V) |

## When to use it
Build and task ordering, course schedules, evaluation order of formulas;
the DFS version fits naturally when you already run DFS (and it detects the
cycle on the way). Kahn's algorithm gives a different valid order and is
easier to make "smallest available first".

## API
`topological_sort_dfs(n, edges)`: integer vector of all n vertices, or
`integer(0)` for a graph with a cycle (and for n = 0). Edges are directed;
weights are ignored. Invalid graph → `tutorial_error`.

## Usage
```r
source("load_all.R")
topological_sort_dfs(6, list(c(5, 2), c(5, 0), c(4, 0), c(4, 1), c(2, 3), c(3, 1)))  # 5 4 2 3 1 0
topological_sort_dfs(3, list())                                                     # 2 1 0
```

## Common mistakes
* Returning the post-order without reversing it
  (`topological_dfs_forgets_to_reverse_post_order`).
* Detecting cycles with a single "visited" flag: an edge to a finished
  vertex is fine, only an edge to a grey one is a cycle
  (`topological_dfs_misses_cycle_via_visited_flag_only`).
* Appending a vertex when it is first visited (pre-order) instead of when it
  finishes.

## How to run
[`topological_sort_dfs.R`](topological_sort_dfs.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphordering/topologicalsortdfs/topological_sort_dfs.R
```

## Related lessons
[topologicalsortkahn](../topologicalsortkahn/README.md),
[cycledetection](../../graphtraversal/cycledetection/README.md),
[dfs](../../graphtraversal/dfs/README.md).
