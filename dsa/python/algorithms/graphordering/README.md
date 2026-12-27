# Graph ordering

Orderings and strongly connected components of **directed** graphs. Plain
inputs: `n` and `edges` (`[u, v]` or `[u, v, w]`, weights ignored). Adjacency
lists come from [`../graphutil`](../graphutil/README.md). The topological sorts
return `[]` when the graph has a cycle; SCCs are normalised (each sorted,
ordered by smallest vertex).

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [topologicalsortkahn](topologicalsortkahn/README.md) | ready | `topological_sort_kahn(n, edges)`: FIFO queue of in-degree-0 vertices, `[]` on a cycle | O(V + E) | O(V + E) |
| [topologicalsortdfs](topologicalsortdfs/README.md) | ready | `topological_sort_dfs(n, edges)`: reverse post-order of a DFS, cycle detection with colours | O(V + E) | O(V + E) |
| [kosaraju](kosaraju/README.md) | ready | `kosaraju(n, edges)`: SCCs with two DFS passes (graph, then its transpose) | O(V + E) | O(V + E) |
| [tarjan](tarjan/README.md) | ready | `tarjan(n, edges)`: SCCs in one DFS with low-link values | O(V + E) | O(V) besides the adjacency lists |

## Usage
```python
from algorithms.graphordering.kosaraju import kosaraju
from algorithms.graphordering.tarjan import tarjan
from algorithms.graphordering.topologicalsortdfs import topological_sort_dfs
from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn

assert topological_sort_kahn(3, [[2, 1], [1, 0]]) == topological_sort_dfs(3, [[2, 1], [1, 0]]) == [2, 1, 0]
assert kosaraju(3, [[0, 1], [1, 0], [1, 2]]) == tarjan(3, [[0, 1], [1, 0], [1, 2]]) == [[0, 1], [2]]
```
