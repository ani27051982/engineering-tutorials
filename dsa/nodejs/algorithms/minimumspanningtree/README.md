# Minimum spanning tree

Connect every vertex of a weighted undirected graph with the minimum total edge
weight. Lessons take plain inputs `(n, edges)` (edges `[u, v, w]`, weight
default 1, negative weights allowed) and use [`../graphutil`](../graphutil/README.md).
A disconnected graph is not an error: both return a minimum spanning **forest**
of `n - components` edges.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Kruskal | [kruskal](kruskal/README.md) | stable sort by weight, accept an edge if union-find joins two components; output in acceptance order | O(E log E) | O(V + E) |
| Prim | [prim](prim/README.md) | lazy Prim: grow a tree with a min-heap of crossing edges, restart for each component | O(E log E) | O(V + E) |

Both give the same total weight and edge count. When the MST is unique they choose
the same edge set (compare after `normaliseEdges` from graphutil); with ties they
may pick different, equally cheap trees.

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
