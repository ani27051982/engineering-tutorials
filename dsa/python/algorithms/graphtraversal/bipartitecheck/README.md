# Bipartite check

## What it is
A graph is **bipartite** when its vertices can be split into two sides so that
every edge connects the two sides; equivalently, it has no odd cycle. The
check produces such a 2-colouring or proves none exists.

```python
is_bipartite(n: int, edges: Iterable[Edge]) -> bool
bipartite_coloring(n: int, edges: Iterable[Edge]) -> list[int]   # 0/1 per vertex, [] if not bipartite
```

Edges are treated as undirected; weights are ignored. A self-loop makes the
graph non-bipartite. `n = 0` is bipartite and its colouring is `[]`, so use
`is_bipartite` for the yes/no answer.

## How it works
1. For every uncoloured vertex in ascending order (so: the smallest vertex of
   each component), colour it **0** and BFS from it (tutorial `Queue`).
2. Give every newly reached neighbour the opposite colour of the vertex it was
   reached from. BFS colours by distance parity from the start.
3. An edge whose two ends already have the **same** colour closes an odd cycle:
   no 2-colouring exists, stop.

**Canonical form:** a connected bipartite graph has exactly two 2-colourings
(swap the colours). Pinning each component's smallest vertex to 0 makes the
answer unique, whatever traversal (BFS or DFS) produced it.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) |

## When to use it
* Matching problems (jobs and workers), two-team scheduling, conflict graphs.
* Detecting odd cycles.

## Usage
```python
from algorithms.graphtraversal.bipartitecheck import bipartite_coloring, is_bipartite

assert bipartite_coloring(4, [[0, 1], [1, 2], [2, 3], [3, 0]]) == [0, 1, 0, 1]
assert is_bipartite(3, [[0, 1], [1, 2], [2, 0]]) is False
assert bipartite_coloring(5, [[1, 2], [4, 3]]) == [0, 0, 1, 0, 1]
```

## Common mistakes
* Checking only the component that contains vertex 0: an odd cycle elsewhere is missed.
* Forgetting that a self-loop is an odd cycle.
* Returning `[]` for "empty graph" and reading it as "not bipartite".

## How to run
Run the demo in `main()` at the end of `bipartite_check.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphtraversal.bipartitecheck.bipartite_check
```

## Related lessons
[bfs](../bfs/README.md), [connectedcomponents](../connectedcomponents/README.md), [cycledetection](../cycledetection/README.md).
