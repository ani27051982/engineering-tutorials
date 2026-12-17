# Dijkstra's algorithm (`Dijkstra`)

Shortest distances from one source to every vertex in a graph with **non-negative** edge
weights. Grows a set of "settled" vertices in order of distance, always settling the closest
unsettled vertex next.

## How it works
1. `dist[source] = 0`, every other distance is infinity. Push `(0, source)` on a min-heap
   (`PriorityQueue`).
2. Pop the entry with the smallest distance `(d, u)`. If `d > dist[u]` it is **stale** (a shorter
   path to `u` was already found): skip it.
3. Otherwise relax each edge `u -> v` of weight `w`: if `dist[u] + w < dist[v]`, set
   `dist[v] = dist[u] + w` and push `(dist[v], v)`.
4. Repeat until the heap is empty. Vertices still at infinity are unreachable and reported as `-1`.

Why it is correct: with non-negative weights, when `u` is popped with its smallest distance, no
path through unsettled vertices can be shorter.

## Complexity
| Time | Space |
|---|---|
| O((V + E) log V) with a binary heap | O(V + E) |

## When to use it
- Road networks, routing, any "cheapest path" with non-negative costs.
- Unweighted graphs: plain BFS is simpler and O(V + E).
- Negative weights: use [Bellman-Ford](../bellmanford/README.md). With a heuristic toward one
  target: [A*](../astar/README.md). All pairs on a small dense graph:
  [Floyd-Warshall](../floydwarshall/README.md).

## Usage
```java
import algorithms.shortestpath.dijkstra.Dijkstra;

int[][] edges = {{0, 1, 4}, {0, 2, 1}, {2, 1, 2}};
Dijkstra.dijkstra(4, edges, true, 0); // [0, 3, 1, -1]
```
`dijkstra(n, edges, directed, source)` returns a `long[]` of distances, `-1` for unreachable.
An edge `{u, v}` without weight counts as weight 1. A negative weight throws
`IllegalArgumentException`.

## Common mistakes
- Running it with negative weights: no error in most implementations, just wrong answers.
- Trying to "decrease the key" of an element already inside `PriorityQueue`: it does not
  re-sort. Push a new entry and skip stale ones instead (lazy deletion).
- Using `int` distances that overflow on long paths; this lesson uses `long`.
- Using `Integer.MAX_VALUE` as infinity and adding a weight to it.

## How to run
`Dijkstra` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.shortestpath.dijkstra.Dijkstra
# or, without make:
mvn -q compile && java -cp target/classes algorithms.shortestpath.dijkstra.Dijkstra
```
