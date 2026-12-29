# Topological sort (Kahn's algorithm)

## What it is
Orders the vertices of a **directed** graph so that every edge `u -> v` has `u`
before `v` (tasks before the tasks that depend on them). Exists only if the
graph has no cycle.

```python
topological_sort_kahn(n: int, edges: Iterable[Edge]) -> list[int]   # [] if there is a cycle
```

Edges are always directed here (an undirected edge would be a 2-cycle), so the
function takes no `directed` flag. Weights, if given, are ignored.

## How it works
1. Build adjacency lists and count each vertex's **in-degree** (incoming edges).
2. Enqueue every vertex with in-degree 0, in **ascending id**, on the tutorial `Queue`.
3. Dequeue `u` (FIFO), output it, and "remove" its outgoing edges: decrement the
   in-degree of each neighbour; enqueue any that drop to 0.
4. If all `n` vertices were output, that is the order. Otherwise the leftover
   vertices sit on a cycle or behind one (reachable from it): return `[]`.

Seeding in ascending id and processing FIFO makes the answer unique, so every
language produces the same order for the shared fixtures.

## Complexity
O(V + E) time, O(V + E) space.

## When to use it
* Build systems, course prerequisites, spreadsheet recalculation, job scheduling.
* Detecting whether a dependency graph has a cycle.
* The DFS-based topological sort is the alternative; Kahn's version is iterative
  and naturally reports cycles.

## Usage
```python
from algorithms.graphordering.topologicalsortkahn import topological_sort_kahn

edges = [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]
assert topological_sort_kahn(6, edges) == [4, 5, 2, 0, 3, 1]
assert topological_sort_kahn(3, [[0, 1], [1, 2], [2, 0]]) == []   # cycle
```

## Common mistakes
* Returning the partial order when a cycle exists instead of signalling it.
* Seeding the queue in an arbitrary order (or using a stack): still a valid order, but not the one the fixtures expect.
* Treating the edges as undirected.

## How to run
Run the demo in `main()` at the end of `topological_sort_kahn.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphordering.topologicalsortkahn.topological_sort_kahn
```
