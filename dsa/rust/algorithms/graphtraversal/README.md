# Graph traversal (Rust)

Walk a graph vertex by vertex. Each algorithm has its own folder; all take plain inputs (`n`,
`edges`, and `directed` / `source` where they matter) and build adjacency lists with
[`graphutil`](../graphutil/README.md). Edge weights are ignored in this category.

| Folder | Function | One-line summary | Time | Status |
|---|---|---|---|---|
| [`bfs/`](bfs/README.md) | `bfs` | level by level with a FIFO queue (the tutorial `Queue`) | O(V + E) | built |
| [`dfs/`](dfs/README.md) | `dfs` | deep first, recursive pre-order | O(V + E) | built |
| [`cycledetection/`](cycledetection/README.md) | `has_cycle` | directed: edge to a GREY vertex; undirected: any edge but the arrival edge to a visited vertex | O(V + E) | built |
| [`connectedcomponents/`](connectedcomponents/README.md) | `connected_components` | one BFS per unreached vertex, output normalised | O(V + E) | built |
| [`bipartitecheck/`](bipartitecheck/README.md) | `is_bipartite`, `bipartite_coloring` | BFS two-colouring, smallest vertex of each component gets 0 | O(V + E) | built |

## Conventions shared by the category

* Adjacency lists keep edge input order, and an undirected edge is appended to both endpoints'
  lists when it is read, so a traversal's order is the same in every language.
* Multigraphs are allowed: self-loops and parallel edges are kept and matter (an undirected
  self-loop or pair of parallel edges is a cycle; a self-loop makes a graph non-bipartite).
* Every function that looks at the whole graph starts from vertices `0, 1, …, n − 1` in order, so
  nothing in a component unreachable from vertex 0 is missed.
* Grouped results (components) are **normalised**: each group sorted, groups ordered by their
  smallest vertex.
* A bad `n`, edge endpoint or source is `Err(DsaError::VertexOutOfRange)`.
