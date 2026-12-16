# Graph ordering (R)

Orders and strongly connected components of directed graphs. Plain inputs `(n, edges)`; helpers in [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [topologicalsortkahn](topologicalsortkahn/README.md) | repeatedly output a vertex of in-degree 0 (FIFO, ascending seed) (`topological_sort_kahn`) | O(V + E) | built |
| [topologicalsortdfs](topologicalsortdfs/README.md) | reverse DFS finishing order, grey neighbour = cycle (`topological_sort_dfs`) | O(V + E) | built |
| [kosaraju](kosaraju/README.md) | strongly connected components with two DFS passes (graph, then transpose) (`kosaraju`) | O(V + E) | built |
| [tarjan](tarjan/README.md) | strongly connected components with one DFS and low-links (`tarjan`) | O(V + E) | built |

Edges are always directed here. Both topological sorts return
`integer(0)` for a graph with a cycle (and for n = 0); both SCC functions
return the same normalised list (each component sorted, components ordered
by smallest vertex), checked in
`tests/integration/test-algorithms_graphordering_scc_topological.R`.

## Adding an algorithm here
Create `algorithms/graphordering/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_graphordering_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
