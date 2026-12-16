# Graph utilities (`GraphUtil`) — support code, not a lesson

Every graph algorithm in this repo takes **plain inputs** instead of a graph object:

| Input | Meaning |
|---|---|
| `int n` | number of vertices; vertices are `0 .. n-1` |
| `int[][] edges` | each row is `{u, v}` (weight 1) or `{u, v, w}` |
| `boolean directed` | whether `{u, v}` is one-way (only where it matters) |
| `int source` | start vertex (only where it matters) |

`GraphUtil` turns those inputs into adjacency lists so each lesson can focus on its algorithm.

## API
| Member | Behaviour |
|---|---|
| `record Edge(int to, int weight)` | one entry of an adjacency list |
| `adjacencyLists(n, edges, directed)` | `List<List<Edge>>`; O(V + E). Lists keep **edge insertion order**, and an undirected edge is appended to both endpoints' lists at the moment it is read. Bad vertex → `IndexOutOfBoundsException`; `n < 0` or an edge with neither 2 nor 3 values → `IllegalArgumentException` |
| `checkVertex(n, v)` | throws `IndexOutOfBoundsException` unless `0 <= v < n` (use it for `source`) |

Traversal orders depend on the insertion-order rule, which is why all six languages produce the
same BFS and DFS orders for the shared fixtures.

## Usage
```java
import algorithms.graphutil.GraphUtil;
import algorithms.graphutil.GraphUtil.Edge;

List<List<Edge>> adj = GraphUtil.adjacencyLists(3, new int[][] {{0, 1, 4}, {1, 2}}, false);
// adj.get(1) = [Edge[to=0, weight=4], Edge[to=2, weight=1]]
```

## Helpers for lessons that work on the raw edge list
Added with the shortest-path, minimum-spanning-tree and graph-ordering lessons; `GraphUtil`
itself is unchanged.

| Class | Member | Behaviour |
|---|---|---|
| `GraphInput` | `validate(n, edges)` | same checks as `adjacencyLists`, without building lists (Bellman-Ford, Kruskal, cycle detection) |
| | `weight(edge)` | the third entry of a row, or 1 for `{u, v}` |
| `GraphGroups` | `normalise(groups)` | canonical form of vertex groups: each ascending, ordered by smallest vertex (components, SCCs) |
| `UnionFind` | `new UnionFind(n)`, `find(x)`, `union(a, b)` | union by rank + path compression, O(α(n)) amortised; `union` returns whether two sets were merged (Kruskal) |

This folder is shared by many graph lessons: add a helper only if several lessons need it, and
never change the behaviour of the existing ones.
