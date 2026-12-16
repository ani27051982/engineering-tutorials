# Graph ordering (R)

Orders and strongly connected components of directed graphs. Plain inputs `(n, edges)`; helpers in [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [topologicalsortkahn](topologicalsortkahn/README.md) | repeatedly output a vertex of in-degree 0 (FIFO, ascending seed) (`topological_sort_kahn`) | O(V + E) | built |
| topologicalsortdfs | reverse DFS finishing order | O(V + E) | coming |
| kosaraju | strongly connected components with two DFS passes | O(V + E) | coming |
| tarjan | strongly connected components with one DFS and low-links | O(V + E) | coming |

## Adding an algorithm here
Create `algorithms/graphordering/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_graphordering_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
