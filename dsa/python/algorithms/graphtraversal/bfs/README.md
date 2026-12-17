# Breadth-first search (BFS)

## What it is
Visits the vertices reachable from a source in order of their distance in
**edges** (hops): the source, then all its neighbours, then theirs, and so on.

```python
bfs(n: int, edges: Iterable[Edge], directed: bool, source: int) -> list[int]
```

Returns the vertices in the order they are reached. It uses the tutorial
`datastructures.queue.Queue`, so the lessons build on each other.

## How it works
1. Build adjacency lists with `algorithms.graphutil.build_adjacency` (insertion order kept).
2. Mark `source` as seen and enqueue it.
3. While the queue is not empty: dequeue `u`, append it to the output, and for
   each neighbour `v` of `u` in adjacency order that is not yet seen, mark it
   seen **and then** enqueue it.
4. The output lists vertices by non-decreasing hop distance from `source`.

## Complexity
O(V + E) time: every vertex is enqueued once and every adjacency entry is read
once. O(V + E) space for the adjacency lists, O(V) for the queue and `seen`.

## When to use it
* Fewest edges/hops between two vertices in an unweighted graph (keep a `parent` array to rebuild the path).
* Level-by-level processing (tree level order, "spreading" simulations).
* Reachability, when you also want distances.
* Weighted graphs need Dijkstra instead.

## Usage
```python
from algorithms.graphtraversal.bfs import bfs

edges = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]]
assert bfs(6, edges, directed=False, source=0) == [0, 1, 2, 3, 4, 5]
```

## Common mistakes
* Marking a vertex seen when it is **dequeued** instead of enqueued: it gets enqueued many times.
* Using `list.pop(0)` as a queue in Python: O(n) per pop, O(V²) overall.
* Iterating neighbours from a `set`: the order (and the output) stops being reproducible.

## How to run
Run the demo in `main()` at the end of `bfs.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphtraversal.bfs.bfs
```
