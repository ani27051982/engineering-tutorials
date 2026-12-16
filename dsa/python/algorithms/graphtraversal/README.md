# Graph traversal

Every graph lesson takes plain inputs: `n` (vertices `0..n-1`), `edges` as
`[u, v]` or `[u, v, w]`, a `directed` flag and a `source` where it matters.
Adjacency lists come from [`../graphutil`](../graphutil/README.md) and keep edge
insertion order, which makes traversal output identical in every language.
Invalid input raises: `ValueError` for a negative `n` or a malformed edge,
`IndexError` for a vertex outside `0..n-1`. Weights are ignored in this category.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [bfs](bfs/README.md) | ready | `bfs(n, edges, directed, source)`: nearest-first order, on the tutorial queue | O(V + E) | O(V + E) |
| [dfs](dfs/README.md) | ready | `dfs(n, edges, directed, source)`: recursive pre-order, no recursion limit | O(V + E) | O(V + E) |
| [cycledetection](cycledetection/README.md) | ready | `has_cycle(n, edges, directed)`: three colours (directed), skip the arrival edge (undirected) | O(V + E) | O(V + E) |
| [connectedcomponents](connectedcomponents/README.md) | ready | `connected_components(n, edges)`: BFS from each unseen vertex, normalised groups | O(V + E) | O(V + E) |
| [bipartitecheck](bipartitecheck/README.md) | ready | `is_bipartite`, `bipartite_coloring`: 2-colour with BFS, fail on an odd cycle | O(V + E) | O(V + E) |

## Usage
```python
from algorithms.graphtraversal.bfs import bfs
from algorithms.graphtraversal.cycledetection import has_cycle
from algorithms.graphtraversal.dfs import dfs

edges = [[0, 1], [0, 2], [1, 3]]
assert bfs(4, edges, directed=False, source=0) == [0, 1, 2, 3]
assert dfs(4, edges, directed=False, source=0) == [0, 1, 3, 2]
assert has_cycle(4, edges, directed=False) is False
```
