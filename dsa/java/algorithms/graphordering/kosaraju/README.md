# Kosaraju's algorithm (`Kosaraju`)

Finds the **strongly connected components** (SCCs) of a directed graph: maximal groups of
vertices where every vertex can reach every other. Two depth-first passes, the second one on the
**transposed** graph (all edges reversed).

## How it works
1. **Pass 1** (original graph): DFS from `0 .. n-1`, appending each vertex to `finishOrder` when
   it finishes.
2. Build the transposed graph.
3. **Pass 2** (transposed graph): take vertices in **decreasing** finish time; each DFS started
   from a not-yet-assigned vertex collects exactly one SCC.
4. Normalise: each SCC ascending, SCCs ordered by smallest vertex.

Why it works: collapse every SCC to one node and you get a DAG (the condensation). The vertex
that finishes last in pass 1 lies in a **source** SCC of that DAG. Reversing the edges turns it
into a **sink**, so a DFS from it in pass 2 cannot leak out and collects exactly its SCC. Then the
next-latest finisher is a source of what remains, and so on.

A self-loop does not merge anything: the vertex is still a singleton SCC.

## Complexity
| Time | Space |
|---|---|
| O(V + E) (two DFS passes + building the transpose) | O(V + E) |

## When to use it
- Condensing a graph into a DAG of components: 2-SAT, finding mutually recursive functions,
  "which web pages all link to each other", deadlock groups.
- Easier to explain than Tarjan; Tarjan does it in one pass with no transposed copy.

## Usage
```java
import algorithms.graphordering.kosaraju.Kosaraju;

int[][] edges = {{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 5}, {5, 3}, {6, 5}, {6, 7}, {7, 6}};
Kosaraju.kosaraju(8, edges); // [[0, 1, 2], [3, 4, 5], [6, 7]]
```

## Common mistakes
- Running pass 2 on the original graph: DFS leaks from one SCC into the next and merges them.
- Processing pass 2 in increasing finish order.
- Deep recursion on huge graphs; use explicit stacks there.

## How to run
`Kosaraju` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.graphordering.kosaraju.Kosaraju
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphordering.kosaraju.Kosaraju
```

## Related lessons
[tarjan](../tarjan/README.md), [topologicalsortdfs](../topologicalsortdfs/README.md),
[connectedcomponents](../../graphtraversal/connectedcomponents/README.md) (the undirected version).
