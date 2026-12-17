# Connected components (`ConnectedComponents`)

Splits an undirected graph into its **connected components**: maximal groups of vertices that can
reach each other. Every vertex belongs to exactly one component; an isolated vertex is a component
of its own.

## How it works
1. Build undirected adjacency lists (edge directions are ignored).
2. Scan vertices `0 .. n-1`. When a vertex is not yet seen, it starts a new component: traverse
   everything reachable from it (here an iterative DFS with an explicit stack, marking vertices
   when they are pushed) and collect the vertices.
3. Sort each component. Because each component is started at its smallest unseen vertex, the
   components already come out ordered by smallest vertex: the repo's canonical form (each group
   ascending, groups ordered by first element), so results compare exactly across languages.

## Complexity
| Time | Space |
|---|---|
| O(V + E) for the traversals, plus O(V log V) to sort inside components | O(V + E) |

## When to use it
- "Which islands / clusters / friend groups exist?", counting networks, checking that a graph is
  connected (exactly one component).
- A spanning forest has exactly `n - components` edges (see the MST lessons).
- For **directed** graphs, "can reach each other" needs strongly connected components
  ([kosaraju](../../graphordering/kosaraju/README.md), [tarjan](../../graphordering/tarjan/README.md)).
- If edges arrive over time and you only need "same component?" queries, union-find is simpler.

## Usage
```java
import algorithms.graphtraversal.connectedcomponents.ConnectedComponents;

ConnectedComponents.connectedComponents(5, new int[][] {{3, 1}}); // [[0], [1, 3], [2], [4]]
```

## Common mistakes
- Forgetting isolated vertices (only collecting vertices that appear in edges).
- Treating edges as directed: `{3, 1}` must connect 1 and 3 both ways.
- Marking vertices when popped instead of when pushed: a vertex can be pushed many times.

## How to run
`ConnectedComponents` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphtraversal.connectedcomponents.ConnectedComponents
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphtraversal.connectedcomponents.ConnectedComponents
```

## Related lessons
[bfs](../bfs/README.md), [dfs](../dfs/README.md), [bipartitecheck](../bipartitecheck/README.md),
[kosaraju](../../graphordering/kosaraju/README.md).
