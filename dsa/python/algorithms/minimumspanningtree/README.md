# Minimum spanning tree

The cheapest set of edges that connects every vertex of a weighted undirected graph. Plain inputs as in every graph lesson (`n`, `edges` as `[u, v, w]`); adjacency lists, where needed, come from [`../graphutil`](../graphutil/README.md).

No algorithm in this category is built yet. Each one will get its own folder
`algorithms/minimumspanningtree/<algorithm>/` with code and a README.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| kruskal | coming | sort edges by weight, add each one that joins two components (union-find) | O(E log E) | O(V + E) |
| prim | coming | grow one tree from a start vertex, always adding the cheapest crossing edge (heap) | O(E log V) | O(V + E) |
