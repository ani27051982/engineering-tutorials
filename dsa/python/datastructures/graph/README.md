# Graph (`AdjacencyListGraph`, `AdjacencyMatrixGraph`)

## What it is
A graph is a set of **vertices** joined by **edges**; edges may be **directed**
(one-way) or undirected. This lesson stores a *simple*, unweighted graph (no
self-loops, no parallel edges) on the fixed vertices `0..n-1`, in the two classic
representations behind the **same interface**:

* **Adjacency list** (`adjacency_list_graph.py`): for every vertex, a list of its neighbours.
* **Adjacency matrix** (`adjacency_matrix_graph.py`): an n x n grid of booleans,
  `matrix[u][v]` is true when the edge `u -> v` exists.

## How it works
```
undirected, n = 4, edges 0-1, 0-2, 2-3

adjacency list            adjacency matrix
0: [1, 2]                    0 1 2 3
1: [0]                    0  . x x .
2: [0, 3]                 1  x . . .
3: [2]                    2  x . . x
                          3  . . x .
```

1. `add_edge(u, v)` checks both vertices, refuses `u == v`, returns `False` if the edge
   exists, otherwise stores it (in both directions for an undirected graph) and counts it once.
2. `remove_edge` undoes exactly that, again in both directions for an undirected graph.
3. `neighbors(u)` returns the out-neighbours **ascending** (the list representation sorts;
   the matrix scans its row, which is already in order).
4. `degree(u)` counts neighbours (out-degree if directed); `in_degree(u)` counts edges
   *into* `u`: a column scan for the matrix, a scan of every list for the list.
5. `edges()` lists `[u, v]` pairs sorted; an undirected edge appears once, as `u < v`.

Note: the graph *algorithms* in `algorithms/` build their own adjacency lists with
`algorithms/graphutil`, which keep edge insertion order instead of sorting.

## Complexity
| Operation | List | Matrix |
|---|---|---|
| `add_edge`, `remove_edge`, `has_edge` | O(deg) | O(1) |
| `neighbors` | O(deg log deg) | O(n) |
| `degree` | O(1) | O(n) |
| `in_degree` | O(V + E) | O(n) |
| `edges` | O((V + E) log E) | O(n^2) |
| space | O(V + E) | O(n^2) |

## API (both classes)
| Method | Returns | Errors |
|---|---|---|
| `Graph(n, directed=False)` | graph on `0..n-1` | `ValueError` if `n < 0` |
| `add_edge(u, v)` | `True` if added, `False` if it existed | `IndexError` out of range, `ValueError` if `u == v` |
| `remove_edge(u, v)`, `has_edge(u, v)` | `bool` | `IndexError` out of range |
| `neighbors(u)` | ascending list | `IndexError` |
| `degree(u)`, `in_degree(u)` | `int` | `IndexError` |
| `edges()` | sorted `[u, v]` pairs | |
| `vertex_count()`, `edge_count()`, `is_directed()` | | |

## When to use it
* Lists for sparse graphs (most real graphs: roads, social networks, dependencies)
  and for algorithms that walk neighbours (BFS, DFS, Dijkstra).
* A matrix for small or dense graphs, or when "is there an edge?" is the hot question
  (Floyd-Warshall works on a matrix directly).
* For weighted graphs or multigraphs, store weights in the lists (or a matrix of
  weights); this teaching class keeps to simple graphs.

## Usage
```python
from datastructures.graph import AdjacencyListGraph, AdjacencyMatrixGraph

for graph in (AdjacencyListGraph(4), AdjacencyMatrixGraph(4)):
    graph.add_edge(0, 2)
    graph.add_edge(1, 0)
    assert graph.add_edge(2, 0) is False        # undirected: already there
    assert graph.neighbors(0) == [1, 2] and graph.degree(0) == 2
    assert graph.edges() == [[0, 1], [0, 2]]

follows = AdjacencyListGraph(3, directed=True)
follows.add_edge(0, 1)
follows.add_edge(2, 1)
assert follows.in_degree(1) == 2 and follows.degree(1) == 0
```

## Common mistakes
* Removing only one direction of an undirected edge.
* Listing (or counting) an undirected edge twice.
* Allowing parallel edges or self-loops in one representation but not the other.
* Confusing out-degree with in-degree in a directed graph.

## How to run
Run the demo in `main()` at the end of `adjacency_list_graph.py`; it prints each step of the lesson, the adjacency-matrix graph included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.graph.adjacency_list_graph
```

## Related lessons
[bfs](../../algorithms/graphtraversal/bfs/README.md), [dfs](../../algorithms/graphtraversal/dfs/README.md),
[dijkstra](../../algorithms/shortestpath/dijkstra/README.md),
[topologicalsortkahn](../../algorithms/graphordering/topologicalsortkahn/README.md),
[disjointset](../disjointset/README.md) (connectivity), [matrix](../matrix/README.md).
