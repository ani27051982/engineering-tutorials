# Minimum spanning tree

The cheapest set of edges that connects every vertex of a weighted undirected graph. Nothing is
built yet in Java; each algorithm will get its own folder (`algorithms.minimumspanningtree.<folder>.<Class>`).

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `int[][] edges` with rows `{u, v}` or `{u, v, w}`, a `directed` flag and a `source` where they matter. [`../graphutil`](../graphutil/README.md) turns them into adjacency lists (insertion order kept; an undirected edge is added to both endpoints when read).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| kruskal | sort edges, add each one that joins two components (union-find) | O(E log E) | O(V + E) | coming |
| prim | grow one tree from a start vertex with a min-heap | O(E log V) | O(V + E) | coming |
