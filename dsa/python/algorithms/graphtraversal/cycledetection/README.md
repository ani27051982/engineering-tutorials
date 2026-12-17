# Cycle detection

## What it is
Decide whether a graph contains a cycle, for **directed** and **undirected**
multigraphs (self-loops and parallel edges allowed and counted).

```python
has_cycle(n: int, edges: Iterable[Edge], directed: bool) -> bool
```

Plain inputs as in every graph lesson: `n` vertices `0..n-1`, edges `[u, v]`
or `[u, v, w]` (weights ignored). Adjacency lists come from
[`../../graphutil`](../../graphutil/README.md).

## How it works
**Directed: three colours.** WHITE = not seen, GREY = on the DFS stack, BLACK = finished.
1. For every WHITE start vertex in ascending order, run a DFS.
2. Entering a vertex colours it GREY; when all its neighbours are done it turns BLACK.
3. An edge to a **GREY** vertex goes back to an ancestor: a cycle (a self-loop
   is the shortest case). An edge to a **BLACK** vertex is harmless: in the
   diamond `0→1→3, 0→2→3`, vertex 3 is reached twice without any cycle.

**Undirected: skip the edge you came by.**
1. DFS from every unseen vertex. Each stack frame remembers the **index** of
   the edge it arrived through.
2. Any other edge to an already seen vertex closes a cycle. Skipping by edge
   index (not by parent vertex) means a second, parallel edge `u–v` *is*
   reported (a 2-cycle in a multigraph), while a single edge is not.

Both DFSs keep an explicit stack of neighbour iterators, so a path of 10 000
vertices does not hit Python's recursion limit.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) |

## When to use it
* Deadlock detection (wait-for graphs), dependency checks before a topological sort.
* Undirected: "does adding this edge create a loop?" (Kruskal answers that with union-find instead).

## Usage
```python
from algorithms.graphtraversal.cycledetection import has_cycle

assert has_cycle(4, [[0, 1], [0, 2], [1, 3], [2, 3]], directed=True) is False   # diamond
assert has_cycle(3, [[0, 1], [1, 2], [2, 0]], directed=True) is True
assert has_cycle(2, [[0, 1]], directed=False) is False
assert has_cycle(2, [[0, 1], [1, 0]], directed=False) is True                     # parallel edges
```

## Common mistakes
* Directed graphs with a single visited flag: the diamond is reported as cyclic.
* Undirected graphs that skip every edge back to the parent **vertex**: parallel edges are missed.
* Undirected graphs that do not skip the arrival edge at all: every edge looks like a cycle.
* Starting only from vertex 0: cycles in other components are missed.

## How to run
Run the demo in `main()` at the end of `cycle_detection.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphtraversal.cycledetection.cycle_detection
```

## Related lessons
[dfs](../dfs/README.md), [topologicalsortdfs](../../graphordering/topologicalsortdfs/README.md),
[kruskal](../../minimumspanningtree/kruskal/README.md) (union-find cycle test).
