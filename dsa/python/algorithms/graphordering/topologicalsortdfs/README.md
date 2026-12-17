# Topological sort (DFS)

## What it is
An ordering of the vertices of a **directed** graph in which every edge
`u → v` has `u` before `v`. It exists exactly when the graph has no cycle (a DAG).
This version uses depth-first search.

```python
topological_sort_dfs(n: int, edges: Iterable[Edge]) -> list[int]   # [] if there is a cycle
```

## How it works
1. DFS from every unvisited vertex in ascending order `0, 1, ..., n−1`,
   neighbours in edge insertion order.
2. When a vertex **finishes** (all its descendants are done), append it to `post`.
3. Answer: `post` reversed.
4. Colours detect cycles: an edge to a GREY vertex (still on the DFS stack),
   or a self-loop, is a back edge → return `[]`.

Why it works: for an edge `u → v` in a DAG, `v` finishes before `u`, so in
reversed finishing order `u` comes first. With no edges the answer is
`[n−1, ..., 1, 0]`. `n = 0` gives `[]`, the same value as "cycle", by design.
The DFS keeps an explicit stack, so long chains do not hit the recursion limit.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) |

## When to use it
* Build systems, task scheduling, course prerequisites, spreadsheet recalculation.
* Kahn's algorithm gives a different (also valid) order and is easier to make
  "smallest available first"; the DFS version is shorter when you already have a DFS.

## Usage
```python
from algorithms.graphordering.topologicalsortdfs import topological_sort_dfs

assert topological_sort_dfs(6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]) == [5, 4, 2, 3, 1, 0]
assert topological_sort_dfs(3, []) == [2, 1, 0]
assert topological_sort_dfs(2, [[0, 1], [1, 0]]) == []
```

## Common mistakes
* Returning the post-order without reversing it.
* Detecting cycles with a single visited flag: an edge to a finished vertex is
  mistaken for a cycle, or a real back edge is missed.
* Starting only from vertex 0: a cycle elsewhere goes unnoticed.

## How to run
Run the demo in `main()` at the end of `topological_sort_dfs.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphordering.topologicalsortdfs.topological_sort_dfs
```

## Related lessons
[topologicalsortkahn](../topologicalsortkahn/README.md), [cycledetection](../../graphtraversal/cycledetection/README.md), [dfs](../../graphtraversal/dfs/README.md).
