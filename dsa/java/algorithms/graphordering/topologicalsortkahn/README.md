# Topological sort, Kahn's algorithm (`TopologicalSortKahn`)

Order the vertices of a **directed acyclic graph** so that every edge `u -> v` has `u` before
`v`: a valid order to run tasks with dependencies, build modules, or take courses with
prerequisites.

## How it works
1. Build adjacency lists (always directed) and count each vertex's **in-degree** (incoming edges).
2. Enqueue every vertex with in-degree 0, in ascending id (the tutorial `CircularQueue` is the
   FIFO). This seeding plus FIFO order makes the result deterministic.
3. Dequeue `u`, append it to the order, and "remove" its outgoing edges: decrement the in-degree
   of each neighbour, enqueuing any neighbour that drops to 0.
4. If fewer than `n` vertices were output, the rest lie on a cycle or behind one (reachable
   from it): return an empty list.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) |

## When to use it
- Scheduling with dependencies, build systems, spreadsheet recalculation order.
- Detecting whether a directed graph has a cycle (the output is short).
- The DFS-based version ([topologicalsortdfs](../topologicalsortdfs/README.md)) gives another valid order.

## Usage
```java
import algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn;

int[][] edges = {{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}};
TopologicalSortKahn.topologicalSort(6, edges);                   // [4, 5, 2, 0, 3, 1]
TopologicalSortKahn.topologicalSort(2, new int[][] {{0, 1}, {1, 0}}); // [] (cycle)
```
`topologicalSort(n, edges)` treats every edge as directed; weights are ignored.

## Common mistakes
- Forgetting the cycle check: returning a partial order as if it were complete.
- Using a priority queue or stack and expecting the same order as the reference: the fixture
  order depends on FIFO with ascending-id seeding.
- Running it on an undirected graph, where every edge is a 2-cycle.

## How to run
`TopologicalSortKahn` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn
# or, without make:
mvn -q compile && java -cp target/classes algorithms.graphordering.topologicalsortkahn.TopologicalSortKahn
```
