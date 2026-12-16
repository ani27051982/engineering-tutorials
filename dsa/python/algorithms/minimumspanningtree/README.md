# Minimum spanning tree

The cheapest set of edges that connects every vertex of a weighted undirected
graph. Plain inputs as in every graph lesson (`n`, `edges` as `[u, v, w]`, a
missing weight is 1); adjacency lists, where needed, come from
[`../graphutil`](../graphutil/README.md). Both lessons return a minimum spanning
**forest** (`n − components` edges), so a disconnected graph is not an error.
Negative weights are allowed; self-loops are never chosen.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [kruskal](kruskal/README.md) | ready | `kruskal(n, edges)`: stable sort by weight, add each edge that joins two components (union-find) | O(E log E) | O(V + E) |
| [prim](prim/README.md) | ready | `prim(n, edges)`: grow a tree from the smallest free vertex, always adding the cheapest crossing edge (heap) | O(E log E) | O(V + E) |

When the minimum spanning forest is unique both return the same edge set; with
ties they may pick different forests of the same total weight.

## Usage
```python
from algorithms.minimumspanningtree.kruskal import kruskal
from algorithms.minimumspanningtree.prim import prim

edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]]
assert sum(w for *_, w in kruskal(5, edges)) == sum(w for *_, w in prim(5, edges)) == 16
```
