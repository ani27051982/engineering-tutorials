# graphutil (support code, not a lesson)

Every graph lesson takes **plain inputs** instead of a `Graph` object:

* `n`: number of vertices, numbered `0..n-1`;
* `edges`: a list of `[u, v]` or `[u, v, w]` (weight `w` defaults to 1);
* `directed`: whether `[u, v]` means only `u -> v` (where it matters);
* `source`: the start vertex (where it matters).

This folder turns those inputs into adjacency lists so each lesson can focus on
its own idea. (The graph *data structure* lesson is in
[`datastructures/graph/`](../../datastructures/graph/README.md).)

## API
```python
Edge = Sequence[int]                              # [u, v] or [u, v, w]
Adjacency = list[list[tuple[int, int]]]           # adjacency[u] = [(v, weight), ...]

build_adjacency(n, edges, directed) -> Adjacency  # O(V + E)
check_vertex(n, u) -> None                        # IndexError if u not in 0..n-1
check_vertex_count(n) -> None                     # ValueError if n < 0
```

`build_adjacency` raises `ValueError` for a negative `n` or an edge that is not
2 or 3 long, and `IndexError` for an endpoint outside `0..n-1`.

## The ordering rule (why outputs match across languages)
`adjacency[u]` keeps the order in which edges were listed, and an undirected
edge `[u, v]` is appended to `adjacency[u]` **and** `adjacency[v]` at the moment
it is read. Traversals visit neighbours in this order, so BFS and DFS produce
exactly the orders in the shared fixtures.

## Usage
```python
from algorithms.graphutil import build_adjacency

adj = build_adjacency(3, [[0, 2], [0, 1, 5]], directed=False)
assert adj == [[(2, 1), (1, 5)], [(0, 5)], [(0, 1)]]
```

## Common mistakes
* Building adjacency from a `set` or `dict` of neighbours: iteration order is no longer the insertion order.
* Adding the reverse entry of an undirected edge later (in a second pass): the neighbour order changes.
* Forgetting the default weight of 1 for `[u, v]` edges.
