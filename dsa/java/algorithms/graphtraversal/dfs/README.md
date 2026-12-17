# Depth-first search (`DepthFirstSearch`)

Explore a graph by going as deep as possible along one path before backing up to try the next
branch. This version is **recursive pre-order**: a vertex is recorded when it is first reached.

## How it works
1. Build adjacency lists from `(n, edges, directed)` with `GraphUtil`.
2. `visit(u)`: mark `u` seen, append it to the order, then for each neighbour `v` of `u` in
   adjacency order, if `v` is not seen, `visit(v)` **completely** before looking at the next
   neighbour.
3. Start with `visit(source)`.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists, seen flags, recursion stack up to V deep) |

## When to use it
- Reachability and connected components.
- The backbone of many graph algorithms: cycle detection, topological sort (DFS version),
  strongly connected components (Tarjan, Kosaraju), articulation points.
- Backtracking-style exploration (mazes, puzzles).
- For shortest paths in edges use [BFS](../bfs/README.md) instead.

## Usage
```java
import algorithms.graphtraversal.dfs.DepthFirstSearch;

int[][] edges = {{0, 1}, {0, 2}, {1, 3}, {1, 4}, {2, 5}};
DepthFirstSearch.dfs(6, edges, false, 0); // [0, 1, 3, 4, 2, 5]
```
`dfs(n, edges, directed, source)` returns the reachable vertices in pre-order. Weights are ignored.

## Common mistakes
- Not marking vertices as seen: infinite recursion on any cycle.
- An iterative version that pushes neighbours in adjacency order: it visits them in *reverse*
  order. Push them in reverse to get the same order as the recursive version.
- Deep recursion on huge path-like graphs (`StackOverflowError`); switch to an explicit stack.

## How to run
`DepthFirstSearch` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphtraversal.dfs.DepthFirstSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphtraversal.dfs.DepthFirstSearch
```
