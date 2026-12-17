# Connected components

## What it is
Split an **undirected** graph into its connected components: maximal groups of
vertices that can reach each other.

```python
connected_components(n: int, edges: Iterable[Edge]) -> list[list[int]]
```

Edges are always treated as undirected; weights are ignored. The result is
**normalised**: every component sorted ascending, components ordered by their
smallest vertex. Isolated vertices are singletons; `n = 0` gives `[]`.

## How it works
1. Build undirected adjacency lists ([`../../graphutil`](../../graphutil/README.md)).
2. For `start = 0, 1, ..., n-1`: if `start` is unseen, BFS from it (on the
   tutorial `Queue`), marking vertices when they are enqueued. Everything the
   BFS reaches is one component.
3. Because starts are tried in ascending order, each component's first vertex
   is its smallest, so components already come out in normalised order; sort
   the members of each.

## Complexity
| Time | Space |
|---|---|
| O(V + E) traversal, plus O(V log V) to sort members | O(V + E) |

## When to use it
* Counting islands / clusters, checking connectivity, labelling regions.
* For a graph that changes by adding edges, union-find answers "same component?" online.
* For **directed** graphs the analogue is strongly connected components (Kosaraju, Tarjan).

## Usage
```python
from algorithms.graphtraversal.connectedcomponents import connected_components

assert connected_components(7, [[4, 2], [5, 0], [3, 1], [2, 6]]) == [[0, 5], [1, 3], [2, 4, 6]]
assert connected_components(2, []) == [[0], [1]]
```

## Common mistakes
* Treating edges as directed: `[[1, 0]]` would leave 0 and 1 apart when starting from 0.
* Forgetting isolated vertices (they never appear in an edge but are components).
* Starting only from vertex 0.

## How to run
Run the demo in `main()` at the end of `connected_components.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphtraversal.connectedcomponents.connected_components
```

## Related lessons
[bfs](../bfs/README.md), [bipartitecheck](../bipartitecheck/README.md),
[kosaraju](../../graphordering/kosaraju/README.md), [tarjan](../../graphordering/tarjan/README.md).
