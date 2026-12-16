# Minimum spanning tree (Go)

Connect every vertex of a weighted undirected graph with the smallest total edge weight. Graphs are given as plain inputs (n, edges); adjacency lists come from [`../graphutil`](../graphutil/README.md).

Each algorithm is its own package with code, unit tests, a runnable
`example_test.go` and a README. Both return a minimum spanning **forest**
(`n - components` edges) as `[u, v, w]` triples, so a disconnected graph is
not an error. Negative weights are allowed; self-loops are never chosen.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Kruskal (sort edges, union-find) | [`kruskal/`](kruskal/README.md) | stable sort by weight, accept an edge iff union-find joins two trees; edges as given, in acceptance order | O(E log E) | O(V + E) |
| Prim (grow from a vertex with a heap) | [`prim/`](prim/README.md) | lazy Prim with a binary heap, restart at the smallest vertex outside the forest | O(E log E) | O(V + E) |

Both always find the same total weight. When the minimum tree is unique they
also find the same edge set (compare after normalising each edge to
`[min(u,v), max(u,v), w]` and sorting); when it is not unique they may pick
different, equally cheap trees.
