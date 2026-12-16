# Minimum spanning tree (Rust)

Connect every vertex of a weighted undirected graph with the smallest total edge weight. Inputs are plain (`n`, `edges`); see `algorithms/graphutil`.

Every algorithm gets its own folder here (`<algorithm>/mod.rs` + `README.md`) and is
declared with `pub mod <algorithm>;` in [`mod.rs`](mod.rs).

| Folder | Algorithm | What it does | Time | Status |
|---|---|---|---|---|
| `kruskal/` | Kruskal | sort edges by weight, add each one that joins two components (union-find) | O(E log E) | coming |
| `prim/` | Prim | grow one tree from a start vertex, always adding the cheapest edge leaving it (min-heap) | O((V + E) log V) | coming |
