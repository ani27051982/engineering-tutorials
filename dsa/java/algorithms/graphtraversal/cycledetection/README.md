# Cycle detection (`CycleDetection`)

Does a graph contain a cycle? One depth-first search answers it, but directed and undirected
graphs need different rules. This lesson handles **multigraphs**: self-loops and parallel edges
are allowed.

## How it works
**Directed** (three colours):
1. WHITE = not visited, GREY = on the recursion stack, BLACK = finished.
2. DFS from every WHITE vertex `0, 1, ..., n-1` (not only from 0: a cycle may be unreachable from
   vertex 0).
3. An edge to a **GREY** vertex closes a cycle (a back edge; a self-loop is the shortest one).
   An edge to a BLACK vertex does not: in the diamond `0→1→3, 0→2→3` vertex 3 is reached twice,
   but there is no way back.

**Undirected** (skip the arrival edge):
1. Every edge can be walked both ways, so returning along the edge you arrived by is not a cycle.
2. DFS remembers the **index of the edge** it arrived by and skips only that edge. Any other edge
   to an already visited vertex closes a cycle.
3. So a single edge `0–1` is acyclic, two parallel edges `0–1, 0–1` form a cycle of length 2, and
   a self-loop `u–u` is a cycle. Skipping "every edge back to the parent vertex" would miss the
   parallel-edge cycle.

(Union-find over the edge list gives the same undirected answer: a cycle exists iff some edge
joins two vertices already in one set.)

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists, colours, recursion stack) |

## When to use it
- Deadlock detection (wait-for graphs), dependency or build graphs ("is there a circular
  import?"), checking that a schedule is possible before a topological sort.
- Validating that an undirected graph is a tree or forest (acyclic).

## Usage
```java
import algorithms.graphtraversal.cycledetection.CycleDetection;

CycleDetection.hasCycle(4, new int[][] {{0, 1}, {0, 2}, {1, 3}, {2, 3}}, true);  // false (diamond)
CycleDetection.hasCycle(2, new int[][] {{0, 1}, {0, 1}}, false);                // true (parallel edges)
```
`hasCycle(n, edges, directed)`; weights are ignored. Bad `n` or endpoints throw like every graph
lesson (`IllegalArgumentException` / `IndexOutOfBoundsException`).

## Common mistakes
- Directed: using a plain visited flag; any vertex reached twice (the diamond) looks like a cycle.
- Undirected: counting the edge back to the parent as a cycle (every edge becomes a cycle), or
  skipping all edges to the parent (parallel edges are missed).
- Starting the DFS only at vertex 0.
- Deep recursion on huge graphs: use an explicit stack there.

## How to run
`CycleDetection` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphtraversal.cycledetection.CycleDetection
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphtraversal.cycledetection.CycleDetection
```

## Related lessons
[dfs](../dfs/README.md), [topologicalsortdfs](../../graphordering/topologicalsortdfs/README.md)
(the same three colours), [connectedcomponents](../connectedcomponents/README.md),
[kruskal](../../minimumspanningtree/kruskal/README.md) (union-find rejects cycle-closing edges).
