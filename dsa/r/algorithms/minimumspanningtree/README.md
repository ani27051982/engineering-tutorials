# Minimum spanning tree (R)

Connect all vertices of a weighted undirected graph with the least total edge weight. Plain inputs `(n, edges)`; helpers in [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| kruskal | add edges cheapest first, skip those that close a cycle (union-find) | O(E log E) | coming |
| prim | grow one tree, always adding the cheapest edge leaving it (heap) | O((V + E) log V) | coming |

Nothing is built here yet: this folder only reserves the category so
that lessons can be added without editing any shared file.

## Adding an algorithm here
Create `algorithms/minimumspanningtree/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_minimumspanningtree_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
