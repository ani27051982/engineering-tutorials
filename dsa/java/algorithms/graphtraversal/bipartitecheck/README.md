# Bipartite check (`BipartiteCheck`)

A graph is **bipartite** if its vertices can be coloured with two colours so that every edge
joins different colours (equivalently: it has no cycle of odd length). Examples: students and
courses, jobs and workers, any tree, any even cycle.

## How it works
1. Process start vertices in ascending order; each uncoloured start vertex gets colour 0 and is
   the start of a BFS.
2. A dequeued vertex `u` gives every uncoloured neighbour the opposite colour `1 - colour[u]`.
3. A neighbour that already has **the same** colour as `u` proves an odd cycle: not bipartite.
   A self-loop joins a vertex to itself, so it always fails. Parallel edges are harmless.
4. Every component is checked, not only the one containing vertex 0.

**Canonical colouring:** a connected bipartite graph has exactly two 2-colourings (swap the
colours). Fixing colour 0 for each component's smallest vertex pins one, whatever traversal order
is used, so results compare exactly across languages.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) |

## When to use it
- Matching problems (people to jobs) start by checking that the graph is bipartite.
- Two-team splits, scheduling with "these two must not share a slot" conflicts when only two
  slots exist, detecting odd cycles.
- With three or more colours the problem (graph colouring) is NP-hard; there is no BFS trick.

## Usage
```java
import algorithms.graphtraversal.bipartitecheck.BipartiteCheck;

int[][] square = {{0, 1}, {1, 2}, {2, 3}, {3, 0}};
BipartiteCheck.isBipartite(4, square);        // true
BipartiteCheck.bipartiteColoring(4, square);  // [0, 1, 0, 1]
BipartiteCheck.bipartiteColoring(3, new int[][] {{0, 1}, {1, 2}, {2, 0}}); // [] (odd cycle)
```
`bipartiteColoring` returns an empty array when the graph is not bipartite; since `n == 0` also
gives an empty array, use `isBipartite` to tell the two apart. Edges are treated as undirected.

## Common mistakes
- Checking only the component of vertex 0: an odd cycle elsewhere is missed.
- Ignoring self-loops (they make the graph non-bipartite).
- Treating "no colouring returned" as "not bipartite" for the empty graph.

## How to run
`BipartiteCheck` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphtraversal.bipartitecheck.BipartiteCheck
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphtraversal.bipartitecheck.BipartiteCheck
```

## Related lessons
[bfs](../bfs/README.md), [connectedcomponents](../connectedcomponents/README.md),
[cycledetection](../cycledetection/README.md).
