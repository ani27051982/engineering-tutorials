# Tarjan's algorithm (`Tarjan`)

Finds the **strongly connected components** (SCCs) of a directed graph in a **single** depth-first
pass, using discovery indices, low-links and a stack of "open" vertices.

## How it works
1. Each vertex gets `index` (discovery order) and `low` (smallest index reachable from its DFS
   subtree using at most one edge back to a vertex still on the stack). Discovered vertices are
   pushed on a stack.
2. For each edge `u → v`:
   - `v` unvisited: recurse, then `low[u] = min(low[u], low[v])`.
   - `v` **on the stack**: its SCC is still open and may contain `u`:
     `low[u] = min(low[u], index[v])`.
   - `v` visited but **off** the stack: its SCC is already complete and cannot contain `u`;
     ignore the edge.
3. After all edges of `u`: if `low[u] == index[u]`, nothing below `u` reaches above it, so `u` is
   the root of an SCC. Pop the stack down to `u`; those vertices are the SCC.
4. Start a DFS from every unvisited vertex `0 .. n-1`; normalise the result (each SCC ascending,
   SCCs ordered by smallest vertex).

## Complexity
| Time | Space |
|---|---|
| O(V + E), one pass | O(V) besides the adjacency lists |

## When to use it
- Same problems as Kosaraju (condensation, 2-SAT, cycles of mutual dependencies), when you want
  one pass and no transposed graph.
- SCCs come out in **reverse topological order** of the condensation, which is handy for
  dynamic programming over it.

## Usage
```java
import algorithms.graphordering.tarjan.Tarjan;

int[][] edges = {{3, 4}, {4, 3}, {0, 1}, {1, 2}, {2, 0}, {2, 3}, {5, 5}};
Tarjan.tarjan(6, edges); // [[0, 1, 2], [3, 4], [5]]
```

## Common mistakes
- Updating `low[u]` from a visited vertex that is **no longer on the stack**: separate SCCs get
  glued together.
- Mixing up the two updates: a tree edge takes `low[v]`, an edge to a stack vertex takes
  `index[v]`. (Using `low[v]` there happens to still find SCCs, but it is not the low-link that
  related algorithms, such as bridge finding, rely on.)
- Forgetting to clear the on-stack flag when popping.

## How to run
`Tarjan` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.graphordering.tarjan.Tarjan
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphordering.tarjan.Tarjan
```

## Related lessons
[kosaraju](../kosaraju/README.md), [topologicalsortdfs](../topologicalsortdfs/README.md),
[cycledetection](../../graphtraversal/cycledetection/README.md).
