# Breadth-first search (`BreadthFirstSearch`)

Explore a graph in "rings": first the source, then every vertex one edge away, then every vertex
two edges away, and so on. Uses a FIFO queue, here the tutorial
[`CircularQueue`](../../../datastructures/queue/README.md).

## How it works
1. Build adjacency lists from `(n, edges, directed)` with `GraphUtil`.
2. Mark `source` as seen and enqueue it.
3. While the queue is not empty: dequeue `u`, append it to the visit order, and for each
   neighbour `v` of `u` in adjacency order that is not yet seen, mark it seen **and then**
   enqueue it.

Because the queue is FIFO, all vertices at distance d are dequeued before any at distance d + 1.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists, seen flags, queue) |

## When to use it
- Shortest paths in **unweighted** graphs (fewest edges), e.g. word ladders, grid mazes.
- Level-by-level processing; finding everything within k hops.
- Checking connectivity and bipartiteness (two-colouring by level).
- For weighted shortest paths use [Dijkstra](../../shortestpath/dijkstra/README.md).

## Usage
```java
import algorithms.graphtraversal.bfs.BreadthFirstSearch;

int[][] edges = {{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 5}};
BreadthFirstSearch.bfs(6, edges, false, 0); // [0, 1, 2, 3, 4, 5]
```
`bfs(n, edges, directed, source)` returns the vertices reachable from `source` in visiting order.
Weights in `{u, v, w}` edges are ignored.

## Common mistakes
- Marking a vertex as seen when it is *dequeued* instead of when it is *enqueued*: it can then
  be queued many times by different neighbours.
- Using a stack (or recursion) by accident: that is DFS and loses the shortest-path property.
- Forgetting that unreachable vertices are simply absent from the result.

## How to run
`BreadthFirstSearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphtraversal.bfs.BreadthFirstSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphtraversal.bfs.BreadthFirstSearch
```
