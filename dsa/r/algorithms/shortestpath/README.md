# Shortest paths (R)

Path lengths in weighted graphs. Plain inputs `(n, edges, directed, source)`; edges `c(u, v, w)`; adjacency lists and the heap come from [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [dijkstra](dijkstra/README.md) | single source, non-negative weights, binary heap with lazy deletion (`dijkstra`) | O((V + E) log V) | built |
| bellmanford | single source, negative weights allowed, detects negative cycles | O(V·E) | coming |
| floydwarshall | all pairs by allowing intermediate vertices one at a time | O(V³) | coming |
| astar | Dijkstra guided by an admissible heuristic | O((V + E) log V) worst | coming |

## Adding an algorithm here
Create `algorithms/shortestpath/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_shortestpath_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
