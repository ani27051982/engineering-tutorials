# Shortest paths (R)

Path lengths in weighted graphs. Plain inputs `(n, edges, directed, source)`; edges `c(u, v, w)`; adjacency lists and the heap come from [`../graphutil`](../graphutil/README.md).

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [dijkstra](dijkstra/README.md) | single source, non-negative weights, binary heap with lazy deletion (`dijkstra`) | O((V + E) log V) | built |
| [bellmanford](bellmanford/README.md) | single source, negative weights allowed, `NA` = unreachable, error on a reachable negative cycle (`bellman_ford`) | O(V·E) | built |
| [floydwarshall](floydwarshall/README.md) | all pairs by allowing intermediate vertices one at a time; error on any negative cycle (`floyd_warshall`) | O(V³) | built |
| [astar](astar/README.md) | Dijkstra guided by the Manhattan-distance heuristic on a grid (`astar_grid`) | O(RC log RC) | built |

How "unreachable" is written differs on purpose: `dijkstra` returns -1
(distances are never negative there), while `bellman_ford` and
`floyd_warshall` return `NA`, because with negative weights -1 is a real
distance.

## Adding an algorithm here
Create `algorithms/shortestpath/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_shortestpath_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
