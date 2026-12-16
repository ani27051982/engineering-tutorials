# Minimum spanning tree (Rust)

Connect every vertex of a weighted undirected graph with the smallest total edge weight. Inputs
are plain (`n`, `edges` as `(u, v, w)` with `w: i64`, negative weights allowed); a disconnected
graph gets a minimum spanning forest. See [`graphutil`](../graphutil/README.md) for vertex checks.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| [`kruskal/`](kruskal/README.md) | Kruskal | sort edges by weight, add each one that joins two components (union-find) | O(E log E) | built |
| [`prim/`](prim/README.md) | Prim | grow one tree from a start vertex, always adding the cheapest edge leaving it (min-heap) | O(E log E) (lazy heap) | built |

Both return the chosen edges; when the MST is unique they choose the same edges, otherwise only
the total weight and the number of edges are guaranteed to match (see the integration test
`algorithms_core_mst_kruskal_prim_agree`).
