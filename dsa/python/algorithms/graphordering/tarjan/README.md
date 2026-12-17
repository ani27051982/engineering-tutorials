# Tarjan's algorithm (strongly connected components)

## What it is
Strongly connected components of a **directed** graph in a **single** DFS,
using discovery indices and low-link values.

```python
tarjan(n: int, edges: Iterable[Edge]) -> list[list[int]]
```

Result normalised like Kosaraju's: each SCC sorted, SCCs ordered by smallest vertex.

## How it works
1. DFS from `0, 1, ..., n−1` (skipping visited). On discovery give `u` the next
   `index[u]`, set `low[u] = index[u]`, push `u` on an SCC stack.
2. For each neighbour `v`:
   * unvisited → visit it, then `low[u] = min(low[u], low[v])`;
   * visited and **still on the stack** → `low[u] = min(low[u], index[v])`;
   * visited and not on the stack → ignore: it belongs to a finished SCC.
3. When `u` finishes and `low[u] == index[u]`, `u` is the root of an SCC: pop
   the stack down to `u`; those vertices are the component.

`low[u]` is the smallest index reachable from `u`'s subtree via tree edges plus
at most one edge back to a vertex on the stack. If it is `u`'s own index, no
vertex below `u` can reach above it, so the SCC closes at `u`.

The "call stack" is explicit (one neighbour iterator per frame); the parent's
low-link is updated when a child frame is popped, exactly where the recursive
version updates it after the call returns.

## Complexity
| Time | Space |
|---|---|
| O(V + E), one DFS | O(V) besides the adjacency lists |

## When to use it
* SCCs with one pass and no transposed graph; SCCs come out in reverse
  topological order of the condensation, handy for 2-SAT.
* The same low-link idea finds bridges and articulation points in undirected graphs.

## Usage
```python
from algorithms.graphordering.tarjan import tarjan

assert tarjan(4, [[0, 1], [1, 0], [1, 2], [2, 3], [3, 2]]) == [[0, 1], [2, 3]]
assert tarjan(2, [[0, 0], [0, 1]]) == [[0], [1]]
```

## Common mistakes
* Updating `low[u]` from a visited vertex that is **not** on the stack: separate SCCs get glued together.
* Using `low[v]` instead of `index[v]` for back edges (works for SCCs but is a
  classic source of confusion; the textbook uses `index[v]`).
* Forgetting `on_stack[x] = False` when popping a component.

## How to run
Run the demo in `main()` at the end of `tarjan.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphordering.tarjan.tarjan
```

## Related lessons
[kosaraju](../kosaraju/README.md), [topologicalsortdfs](../topologicalsortdfs/README.md).
