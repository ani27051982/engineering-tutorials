# Minimum spanning tree

Connect every vertex of a weighted undirected graph with the minimum total edge weight. Lessons take plain inputs (n, edges) and use ../graphutil.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Kruskal | `kruskal/` (coming) | sort edges, add if union-find joins two components | O(E log E) | O(V + E) |
| Prim | `prim/` (coming) | grow one tree with a min-heap of crossing edges | O(E log V) | O(V + E) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
