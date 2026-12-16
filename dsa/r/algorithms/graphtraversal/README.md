# Graph traversal (R)

Visit the vertices of a graph. Every lesson takes plain inputs `(n, edges, directed, source)` (only the ones it needs) and builds adjacency lists with [`../graphutil`](../graphutil/README.md). Graphs may have self-loops and parallel edges; weights are ignored in this category. The depth-first searches are iterative (explicit frames) because R allows only a few thousand nested calls.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [bfs](bfs/README.md) | visit by distance from the source using the tutorial Queue (`bfs`) | O(V + E) | built |
| [dfs](dfs/README.md) | go deep first, pre-order, explicit stack frames (`dfs`) | O(V + E) | built |
| [cycledetection](cycledetection/README.md) | does a directed (three colours) or undirected (skip the arrival edge) multigraph contain a cycle? (`has_cycle`) | O(V + E) | built |
| [connectedcomponents](connectedcomponents/README.md) | groups of mutually reachable vertices of an undirected graph, normalised (`connected_components`) | O(V + E) | built |
| [bipartitecheck](bipartitecheck/README.md) | 2-colour the graph (smallest vertex of each component gets 0) or detect an odd cycle (`is_bipartite`, `bipartite_coloring`) | O(V + E) | built |

## Adding an algorithm here
Create `algorithms/graphtraversal/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_graphtraversal_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
