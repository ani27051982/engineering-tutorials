# Graph traversal

Every graph lesson takes plain inputs: `n` (vertices `0..n-1`), `edges` as
`[u, v]` or `[u, v, w]`, a `directed` flag and a `source` where it matters.
Adjacency lists come from [`../graphutil`](../graphutil/README.md) and keep edge
insertion order, which makes traversal output identical in every language.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [bfs](bfs/README.md) | ready | `bfs(n, edges, directed, source)`: nearest-first order, on the tutorial queue | O(V + E) | O(V + E) |
| [dfs](dfs/README.md) | ready | `dfs(n, edges, directed, source)`: recursive pre-order, no recursion limit | O(V + E) | O(V + E) |
| cycledetection | coming | find whether a directed or undirected graph has a cycle (DFS colours / parent check) | O(V + E) | O(V) |
| connectedcomponents | coming | label each vertex with its component in an undirected graph | O(V + E) | O(V) |
| bipartitecheck | coming | 2-colour the graph with BFS, fail on an odd cycle | O(V + E) | O(V) |

## Usage
```python
from algorithms.graphtraversal.bfs import bfs
from algorithms.graphtraversal.dfs import dfs

edges = [[0, 1], [0, 2], [1, 3]]
assert bfs(4, edges, directed=False, source=0) == [0, 1, 2, 3]
assert dfs(4, edges, directed=False, source=0) == [0, 1, 3, 2]
```
