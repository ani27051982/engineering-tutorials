# Graph ordering

Orderings and strongly connected components of **directed** graphs. Plain
inputs: `n` and `edges` (`[u, v]` or `[u, v, w]`, weights ignored). Adjacency
lists come from [`../graphutil`](../graphutil/README.md).

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [topologicalsortkahn](topologicalsortkahn/README.md) | ready | `topological_sort_kahn(n, edges)`: FIFO queue of in-degree-0 vertices, `[]` on a cycle | O(V + E) | O(V + E) |
| topologicalsortdfs | coming | reverse post-order of a DFS, cycle detection with colours | O(V + E) | O(V) |
| kosaraju | coming | strongly connected components with two DFS passes (graph and its transpose) | O(V + E) | O(V + E) |
| tarjan | coming | strongly connected components in one DFS with low-link values | O(V + E) | O(V) |

## Usage
```python
from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn

assert topological_sort_kahn(3, [[2, 1], [1, 0]]) == [2, 1, 0]
```
