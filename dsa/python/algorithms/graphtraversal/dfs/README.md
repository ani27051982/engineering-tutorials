# Depth-first search (DFS)

## What it is
Goes as deep as possible along one branch before backtracking. This lesson
returns the **recursive pre-order**: a vertex is output when it is first
visited, neighbours are tried in adjacency (insertion) order.

```python
dfs(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int]
```

## How it works
The textbook definition is recursive:

```python
def visit(u):
    seen[u] = True; order.append(u)
    for v, _ in adjacency[u]:
        if not seen[v]:
            visit(v)
```

CPython stops at about 1000 nested calls, so a path of 10,000 vertices would
crash. We simulate the call stack instead:

1. Output `source`, mark it seen, push an **iterator** over its neighbours.
2. Look at the top iterator and advance it to the next unseen neighbour `v`.
   If there is one: output and mark `v`, push an iterator over `v`'s neighbours
   (the "recursive call").
3. If the top iterator is exhausted, pop it (the "return").
4. Stop when the stack is empty.

Keeping the iterator (not just the vertex) on the stack is what makes the order
identical to the recursive version. Pushing all neighbours at once, in adjacency order,
would not: the last one comes off the stack first.

## Complexity
O(V + E) time, O(V + E) space (adjacency lists, `seen`, and a stack of at most V iterators).

## When to use it
* Reachability, connected components, cycle detection, topological sort (DFS version), backtracking.
* When you need to explore one path fully before trying the next.
* Shortest paths: use BFS (unweighted) or Dijkstra (weighted) instead.

## Usage
```python
from algorithms.graphtraversal.dfs import dfs

edges = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]]
assert dfs(6, edges, directed=False, source=0) == [0, 1, 3, 4, 2, 5]
```

## Common mistakes
* A literally recursive DFS in Python on a long path: `RecursionError` (named regression test).
* An iterative DFS that pushes all neighbours at once in adjacency order: it visits them in
  reverse. Pushing them in reverse order gives the recursive order.
* Marking vertices seen only when popped in that push-all version: vertices are output twice.

## How to run
Run the demo in `main()` at the end of `dfs.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphtraversal.dfs.dfs
```
