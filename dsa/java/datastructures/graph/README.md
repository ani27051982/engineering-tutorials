# Graph (`Graph`, `AdjacencyListGraph`, `AdjacencyMatrixGraph`)

A graph is a set of vertices joined by edges. This lesson is about **storing** one: the same
`Graph` interface is implemented twice, so you can compare the two classic representations
operation by operation. The graphs are **simple and unweighted**: vertices are the fixed range
`0..n-1`, there are no self-loops and no parallel edges, and an undirected edge is stored in
both directions but counted and listed once.

```
undirected, n = 4, edges {0-1, 0-2, 2-3}

adjacency list            adjacency matrix
0: [1, 2]                     0 1 2 3
1: [0]                    0 [ . X X . ]
2: [0, 3]                 1 [ X . . . ]
3: [2]                    2 [ X . . X ]
                          3 [ . . X . ]   (symmetric for undirected graphs)
```

## How it works
- **Adjacency list**: one list of neighbours per vertex. `addEdge(u, v)` checks `u`'s list for
  `v` (refusing a parallel edge), appends `v` (and `u` to `v`'s list if undirected).
  `neighbors(u)` sorts a copy, so the output is ascending. `inDegree` of a directed graph has to
  scan every list.
- **Adjacency matrix**: an n×n `boolean` grid; an edge is one cell (two symmetric cells if
  undirected). Lookups and updates are a single array access; `neighbors(u)` scans row `u`,
  `inDegree(u)` scans column `u`.
- `edges()` returns `[u, v]` pairs sorted lexicographically; an undirected edge appears once
  with `u < v` (the matrix reads only its upper triangle).

## Complexity
| Operation | Adjacency list | Adjacency matrix |
|---|---|---|
| `addEdge`, `removeEdge`, `hasEdge` | O(deg) | O(1) |
| `neighbors(u)` | O(deg log deg) | O(n) |
| `degree(u)` | O(1) | O(n) |
| `inDegree(u)` (directed) | O(V + E) | O(n) |
| `edges()` | O(V + E log E) | O(n²) |
| Space | O(V + E) | O(n²) |

## When to use which
- **List**: sparse graphs (E much smaller than n²), which is most real graphs, and any algorithm
  that iterates neighbours (BFS, DFS, Dijkstra).
- **Matrix**: small or dense graphs, or when "is there an edge u→v?" dominates (Floyd-Warshall,
  transitive closure). 10,000 vertices already cost 100 million cells.
- Weighted graphs, multigraphs or self-loops need a different design (store weights in the list
  entries or an `int[][]` matrix).

## API (`Graph`)
| Method | Behaviour |
|---|---|
| `new AdjacencyListGraph(n, directed)`, `new AdjacencyMatrixGraph(n, directed)` | `IllegalArgumentException` if `n < 0` |
| `addEdge(u, v)` | `true` if added, `false` if it existed; self-loop → `IllegalArgumentException` |
| `removeEdge(u, v)`, `hasEdge(u, v)` | |
| `neighbors(u)` | ascending (out-neighbours if directed) |
| `degree(u)`, `inDegree(u)` | out-degree / in-degree; equal when undirected |
| `edges()` | sorted `[u, v]` lists |
| `vertexCount()`, `edgeCount()`, `isDirected()` | |
Any vertex outside `0..n-1` throws `IndexOutOfBoundsException`.

## Usage
```java
Graph g = new AdjacencyListGraph(4, false);
g.addEdge(0, 2);
g.addEdge(0, 1);
g.addEdge(2, 3);
g.addEdge(1, 0);         // false: same undirected edge
g.neighbors(0);          // [1, 2]
g.edges();               // [[0, 1], [0, 2], [2, 3]]
```

## Common mistakes
- Removing only one direction of an undirected edge.
- Listing or counting each undirected edge twice.
- `list.remove(v)` on a `List<Integer>` removes the element at *index* v; use
  `remove(Integer.valueOf(v))`.
- Mixing this class with the algorithm lessons' `GraphUtil` adjacency lists, which keep **edge
  insertion order** (traversal orders depend on it); this class sorts its neighbours.

## How to run
`AdjacencyListGraph` has a `main` that demonstrates this lesson (it covers `AdjacencyMatrixGraph`
too) and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.graph.AdjacencyListGraph
# or, without make:
mvn -q compile && java -cp target/classes datastructures.graph.AdjacencyListGraph
```

## Related lessons
[bfs](../../algorithms/graphtraversal/bfs/README.md), [dfs](../../algorithms/graphtraversal/dfs/README.md),
[dijkstra](../../algorithms/shortestpath/dijkstra/README.md) (algorithms on plain edge lists),
[disjointset](../disjointset/README.md) (connected components without traversal).
