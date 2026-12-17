# Graph representations (`AdjacencyListGraph`, `AdjacencyMatrixGraph`)

A **graph** is a set of vertices joined by edges. This lesson stores a *simple,
unweighted* graph (no self-loops, no parallel edges) on vertices `0..n-1`, in
the two classic ways, behind the SAME interface so you can compare them.

| File | Class | Storage |
|---|---|---|
| [`adjacency-list-graph.js`](adjacency-list-graph.js) | `AdjacencyListGraph` | for each vertex, the list of its neighbours |
| [`adjacency-matrix-graph.js`](adjacency-matrix-graph.js) | `AdjacencyMatrixGraph` | n x n grid, `matrix[u][v] = 1` if the edge exists |
| [`graph-checks.js`](graph-checks.js) | (internal) | argument checks shared by both |

```
edges 0-1, 0-2, 1-2, 2-3 (undirected)

adjacency list            adjacency matrix
0: [1, 2]                    0 1 2 3
1: [0, 2]                 0 [0 1 1 0]
2: [0, 1, 3]              1 [1 0 1 0]
3: [2]                    2 [1 1 0 1]
                          3 [0 0 1 0]
```

## How it works
- An **undirected** edge `{u, v}` is stored in both directions (both lists / both cells,
  so the matrix is symmetric) but counted once in `edgeCount()` and listed once in
  `edges()` as `[min, max]`.
- A **directed** edge `u -> v` is stored once; `degree(u)` is the out-degree and
  `inDegree(u)` counts edges into `u` (a scan of all lists, or one matrix column).
- `addEdge` returns `false` for an edge that already exists and throws on a self-loop or an
  out-of-range vertex; `removeEdge` returns `false` for a missing edge.
- `neighbors(u)` is ascending in both classes. Note: the graph *algorithms* in
  `algorithms/graphutil` build their own adjacency lists that keep edge-insertion order.

## Complexity (`deg` = degree of the vertex)

| Operation | Adjacency list | Adjacency matrix |
|---|---|---|
| `addEdge`, `removeEdge`, `hasEdge` | O(deg) | O(1) |
| `neighbors` | O(deg log deg) | O(n) |
| `degree` | O(1) | O(n) |
| `inDegree` (directed) | O(V + E) | O(n) |
| `edges` | O(V + E log E) | O(n²) |
| Space | O(V + E) | O(n²) |

## When to use which
- **List**: sparse graphs (E much smaller than n²), which is most real graphs; BFS/DFS run
  in O(V + E).
- **Matrix**: small or dense graphs, O(1) edge tests, algorithms that read the grid
  (Floyd-Warshall, adjacency-matrix powers). 10,000 vertices already cost 100 MB of cells.

## API (both classes)

| Method | Returns | Errors |
|---|---|---|
| `new Graph(n, directed = false)` | graph | `RangeError` if `n < 0` |
| `addEdge(u, v)` | `true` if added, `false` if it existed | `RangeError`: out of range, or `u === v` |
| `removeEdge(u, v)` | `true` if removed | `RangeError`: out of range |
| `hasEdge(u, v)` | boolean | `RangeError`: out of range |
| `neighbors(u)` | ascending list | `RangeError`: out of range |
| `degree(u)`, `inDegree(u)` | number | `RangeError`: out of range |
| `edges()` | `[[u, v], ...]` sorted | |
| `vertexCount()`, `edgeCount()`, `isDirected()` | number, number, boolean | |

## Usage

```js
import { AdjacencyListGraph, AdjacencyMatrixGraph } from './index.js';

for (const Graph of [AdjacencyListGraph, AdjacencyMatrixGraph]) {
  const g = new Graph(4);           // undirected
  g.addEdge(2, 0);
  g.addEdge(0, 1);
  g.addEdge(0, 2);                  // false: already there as 2-0
  g.neighbors(0);                   // [1, 2]
  g.edges();                        // [[0, 1], [0, 2]]
}
```

## Common mistakes
- Removing only one direction of an undirected edge (a "half edge" stays behind).
- Accepting parallel edges or self-loops in the list version: the matrix cannot represent
  them, so the two versions would disagree.
- Listing undirected edges twice (`[0, 3]` and `[3, 0]`).
- Choosing a matrix for a big sparse graph: O(n²) memory and O(n) per `neighbors`.

## How to run
`adjacency-list-graph.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing. The same demo also exercises `AdjacencyMatrixGraph`.

```bash
cd dsa/nodejs
node datastructures/graph/adjacency-list-graph.js
```

## Related lessons
- [`../../algorithms/graphtraversal`](../../algorithms/graphtraversal/README.md): BFS, DFS.
- [`../../algorithms/graphutil`](../../algorithms/graphutil/README.md): adjacency lists for the algorithms.
- [`../disjointset`](../disjointset/README.md): connectivity without traversal.
- Regression bugs: `tests/regression/datastructures-graph-bugs.test.js`.
