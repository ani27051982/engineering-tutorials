# Graph utilities (R) — support code, not a lesson

Files: [`adjacency.R`](adjacency.R), [`graph_min_heap.R`](graph_min_heap.R)

Every graph algorithm lesson (`graphtraversal/`, `shortestpath/`,
`minimumspanningtree/`, `graphordering/`) takes the same **plain inputs** as
in the other five languages:

| Input | Meaning |
|---|---|
| `n` | number of vertices; vertices are `0..n-1` |
| `edges` | list of `c(u, v)` or `c(u, v, w)` (a list of lists from a JSON fixture works too); `w` defaults to 1 |
| `directed` | `TRUE` for one-way edges, where the algorithm cares |
| `source` | start vertex, where the algorithm needs one |

and turns them into adjacency lists with the helpers here. `load_all.R`
sources this folder **before** every other algorithm folder.

## API
| Function / class | Returns |
|---|---|
| `graphutil_adjacency(n, edges, directed)` | `list(n, directed, targets, weights)`; `targets[[u + 1]]` / `weights[[u + 1]]` list u's out-edges in **edge insertion order**; an undirected edge is appended to both endpoints at insertion time |
| `graphutil_neighbors(adj, u)` | integer vector of u's out-neighbours |
| `graphutil_check_vertex(u, n)` | `u` as an integer, or `tutorial_index_error` |
| `graphutil_check_vertex_count(n)` | `n` as an integer, or `tutorial_value_error` |
| `GraphMinHeap$new()` with `push(key, value)`, `pop()`, `peek()`, `size()`, `is_empty()` | binary min-heap; `pop`/`peek` return `list(key, value)`; O(log n) push/pop |

Building the adjacency lists is O(V + E). Invalid vertices raise
`tutorial_index_error`; a malformed edge, weight, `n` or `directed` raises
`tutorial_value_error`.

## Usage
```r
source("load_all.R")
adj <- graphutil_adjacency(3, list(c(0, 2), c(0, 1, 5)), directed = FALSE)
graphutil_neighbors(adj, 0)   # 2 1  (insertion order)
adj$weights[[1]]              # 1 5
```

## Notes for lesson authors
* Every global here starts with `graphutil_` (or is `GraphMinHeap`) so no
  lesson can clash with it; pick equally specific names in your own files.
* `GraphMinHeap` is deliberately not called `MinHeap`: the heap lesson in
  `datastructures/heap` owns the general heap and priority queue names.
* Keep insertion order: the BFS/DFS fixtures depend on it.
* Do not edit these files to add a lesson; if a lesson needs another helper,
  keep it inside the lesson's own file with a lesson-specific name.

## Common mistakes
* Sorting neighbour lists "for neatness": it changes every traversal order.
* Adding an undirected edge to one list only.
* Using 1-based vertex ids in the public API; vertices are `0..n-1` and the
  `+ 1` happens only when indexing R lists.
