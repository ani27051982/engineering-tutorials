# Graph traversal (R)

Visit the vertices of a graph. Every lesson takes plain inputs `(n, edges, directed, source)` and builds adjacency lists with [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [bfs](bfs/README.md) | visit by distance from the source using the tutorial Queue (`bfs`) | O(V + E) | built |
| [dfs](dfs/README.md) | go deep first, pre-order, explicit stack frames (`dfs`) | O(V + E) | built |
| cycledetection | does a directed or undirected graph contain a cycle? | O(V + E) | coming |
| connectedcomponents | label the connected components of an undirected graph | O(V + E) | coming |
| bipartitecheck | 2-colour the graph or find an odd cycle | O(V + E) | coming |

## Adding an algorithm here
Create `algorithms/graphtraversal/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_graphtraversal_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
