# Graph traversal (Rust)

Visit every vertex reachable from a source. Each algorithm has its own folder; all take plain
inputs (`n`, `edges`, `directed`, `source`) and build adjacency lists with
[`graphutil`](../graphutil/README.md).

| Folder | Function | One-line summary | Time | Status |
|---|---|---|---|---|
| [`bfs/`](bfs/README.md) | `bfs` | level by level with a FIFO queue (the tutorial `Queue`) | O(V + E) | built |
| [`dfs/`](dfs/README.md) | `dfs` | deep first, recursive pre-order | O(V + E) | built |
| `cycledetection/` | | does the graph contain a cycle (directed: colours; undirected: parent check) | O(V + E) | coming |
| `connectedcomponents/` | | label each vertex with its component | O(V + E) | coming |
| `bipartitecheck/` | | two-colour the graph or find an odd cycle | O(V + E) | coming |
