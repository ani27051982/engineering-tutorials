# Minimum spanning tree (R)

Connect all vertices of a weighted undirected graph with the least total edge weight. Plain inputs `(n, edges)`, edges undirected, `w` defaulting to 1; helpers in [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [kruskal](kruskal/README.md) | add edges cheapest first (stable sort), skip those that close a cycle (union-find) (`kruskal`) | O(E log E) | built |
| [prim](prim/README.md) | grow one tree at a time, always adding the cheapest edge leaving it (lazy heap) (`prim`) | O(E log E) | built |

Both return the minimum spanning **forest** (`n - components` edges) as a
list of edges `c(u, v, w)`: a disconnected graph is not an error. Negative
weights and parallel edges are allowed; self-loops are never chosen.

## Adding an algorithm here
Create `algorithms/minimumspanningtree/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_minimumspanningtree_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
