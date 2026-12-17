# Graph: adjacency list and adjacency matrix (R)

| Variant | File | Class |
|---|---|---|
| Adjacency lists | [`adjacency_list_graph.R`](adjacency_list_graph.R) | `AdjacencyListGraph` |
| Adjacency matrix | [`adjacency_matrix_graph.R`](adjacency_matrix_graph.R) | `AdjacencyMatrixGraph` |
| Shared argument checks | [`graph_common.R`](graph_common.R) | functions `ds_graph_*` |

## Concept
A **graph** is a set of vertices and edges between them. Here the vertices
are `0..n-1` (fixed at construction), edges are unweighted, and the graph is
**simple**: no self-loops, no parallel edges. A *directed* edge `u -> v` goes
one way; an *undirected* edge `{u, v}` goes both ways and counts once.

The two classes have the **same interface** and differ only in storage:

```
undirected, edges {0,1} {0,2} {1,2} {2,3}

adjacency lists            adjacency matrix
0: 1 2                       0 1 2 3
1: 0 2                    0  . X X .
2: 0 1 3                  1  X . X .
3: 2                      2  X X . X
                          3  . . X .
```

* **Adjacency list**: for every vertex, the vector of its neighbours.
  Space O(V + E); scanning a vertex's neighbours costs its degree.
* **Adjacency matrix**: an n × n logical matrix, `[u, v]` is TRUE when the
  edge exists (symmetric for undirected graphs). Space O(V²); `has_edge` is a
  single cell read.

## How it works
* **add_edge(u, v)**: check both vertices and reject `u == v`; if the edge
  already exists return `FALSE`; otherwise store it (in both directions when
  undirected) and return `TRUE`. Self-loops and parallel edges are refused by
  both classes so they stay interchangeable (a matrix cannot represent them).
* **remove_edge(u, v)**: remove it, in both directions when undirected.
* **neighbors(u)**: the list sorts its vector; the matrix reads row u left
  to right, which is already ascending.
* **degree(u)**: neighbours (out-degree when directed). **in_degree(u)**: edges
  into u: the matrix counts column u; the list must scan every vertex's list.
* **edges()**: every edge as `c(u, v)`, sorted; an undirected edge is listed
  once, as `u < v`.

## Complexity
| Operation | Adjacency list | Adjacency matrix |
|---|---|---|
| `add_edge`, `remove_edge`, `has_edge` | O(deg) | O(1) |
| `neighbors(u)` | O(deg log deg) | O(V) |
| `degree(u)` | O(1) | O(V) |
| `in_degree(u)` (directed) | O(V + E) | O(V) |
| `edges()` | O(V + E log E) | O(V²) |
| space | O(V + E) | O(V²) |

## When to use / when not
* Lists for sparse graphs (most real ones: roads, social networks,
  dependencies) and for algorithms that iterate over neighbours (BFS, DFS,
  Dijkstra).
* A matrix for small or dense graphs, frequent "is there an edge?" questions,
  or algorithms that read every pair anyway (Floyd-Warshall).
* Neither handles weights or multi-edges; the algorithm lessons take plain
  `(n, edges)` inputs instead.

## API (both classes)
| Method | Returns |
|---|---|
| `$new(n, directed)` | graph; `tutorial_value_error` for `n < 0` |
| `add_edge(u, v)` | `TRUE` if added, `FALSE` if it existed; `tutorial_index_error` out of range, `tutorial_value_error` for `u == v` |
| `remove_edge(u, v)` | `TRUE` if removed, `FALSE` if absent |
| `has_edge(u, v)` | `TRUE`/`FALSE` |
| `neighbors(u)` | ascending integer vector |
| `degree(u)`, `in_degree(u)` | integers |
| `edges()` | list of `c(u, v)`, sorted |
| `vertex_count()`, `edge_count()` | integers |

## Usage
```r
source("load_all.R")
g <- AdjacencyListGraph$new(4, directed = FALSE)
g$add_edge(0, 2); g$add_edge(0, 1); g$add_edge(2, 3)
g$neighbors(0)       # 1 2
g$add_edge(2, 0)     # FALSE: {0, 2} already exists
g$edges()            # list(c(0, 1), c(0, 2), c(2, 3))
m <- AdjacencyMatrixGraph$new(3, directed = TRUE)
m$add_edge(0, 1); m$add_edge(2, 1)
m$in_degree(1)       # 2
bfs(4, g$edges(), directed = FALSE, source = 0)   # 0 1 2 3, the algorithm lesson
```

## Common mistakes
* Removing only one direction of an undirected edge.
* Counting an undirected edge twice (in `edge_count` or in `edges()`).
* Accepting a parallel edge in the list version: the two classes then disagree.
* Confusing this class with the algorithm lessons' adjacency lists
  (`algorithms/graphutil`), which keep **insertion order**; this class
  returns neighbours **sorted**.

## How to run
[`adjacency_list_graph.R`](adjacency_list_graph.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/graph/adjacency_list_graph.R
```

## Related lessons
* [BFS](../../algorithms/graphtraversal/bfs/README.md),
  [DFS](../../algorithms/graphtraversal/dfs/README.md),
  [Dijkstra](../../algorithms/shortestpath/dijkstra/README.md).
* [Disjoint set](../disjointset/README.md): connectivity under edge insertions;
  an integration test checks it against BFS on this class's edges.
