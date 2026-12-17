# Topological sort by DFS (`TopologicalSortDfs`)

A topological order lists the vertices of a directed acyclic graph (DAG) so that every edge
`u → v` has `u` before `v` (course prerequisites, build steps). This version uses depth-first
search: a vertex **finishes** only after everything reachable from it has finished, so the
reverse of the finishing order is a topological order.

## How it works
1. Colours: WHITE (not visited), GREY (on the recursion stack), BLACK (finished).
2. For `start = 0, 1, ..., n-1` (ascending, skipping visited vertices) run a DFS, neighbours in
   adjacency order. When a vertex finishes (all its neighbours done), append it to `post`.
3. An edge to a **GREY** vertex means a cycle (a self-loop counts): return `[]`.
4. Answer: `post` reversed.

Why it works: for an edge `u → v` in a DAG, `v` finishes before `u`. Either the DFS reaches `v`
from `u` (so `v` finishes first), or `v` was already finished (BLACK). `v` cannot be GREY, that
would be a cycle.

With no edges and `n = 3` the answer is `[2, 1, 0]`, while Kahn's algorithm gives `[0, 1, 2]`;
both are valid. A DAG usually has many topological orders.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists, colours, recursion stack) |

## When to use it
- Build systems, task scheduling, spreadsheet recalculation, course planning.
- When you are already running a DFS (e.g. for cycle detection or SCCs) the order comes for free.
- When you want a level-by-level or "smallest available first" order, or no recursion, use Kahn.

## Usage
```java
import algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs;

int[][] edges = {{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}};
TopologicalSortDfs.topologicalSortDfs(6, edges); // [5, 4, 2, 3, 1, 0]
TopologicalSortDfs.topologicalSortDfs(3, new int[][] {{0, 1}, {1, 2}, {2, 0}}); // [] (cycle)
```
`n = 0` also returns `[]` (same value as "cycle", by design of the shared contract).

## Common mistakes
- Returning the post-order without reversing it: every edge then points backwards.
- Detecting cycles with a single visited flag: an edge to a finished vertex (diamond shape) looks
  like a cycle, or real cycles are missed. You need the GREY state.
- Appending the vertex when it is first visited (pre-order) instead of when it finishes.

## How to run
`TopologicalSortDfs` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphordering.topologicalsortdfs.TopologicalSortDfs
```

## Related lessons
[topologicalsortkahn](../topologicalsortkahn/README.md),
[cycledetection](../../graphtraversal/cycledetection/README.md), [kosaraju](../kosaraju/README.md)
(also uses finishing order).
