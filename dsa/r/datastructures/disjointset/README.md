# Disjoint set / union-find (R)

File: [`disjoint_set.R`](disjoint_set.R) · class `DisjointSet` (R6)

## Concept
A **disjoint-set forest** keeps the elements `0..n-1` split into
non-overlapping sets and answers two questions fast: *which set is x in?*
(`find`) and *merge the sets of a and b* (`union`). Each set is a tree whose
nodes point at their parent; the root points at itself and is the set's
**representative**. Two elements are in the same set when `find` returns the
same root.

```
parent: 0 -> 0, 1 -> 0, 2 -> 0, 3 -> 3, 4 -> 3        sets {0, 1, 2} and {3, 4}
      0       3
     / \      |
    1   2     4
```

## How it works
* **find(x)**: follow parent links to the root. **Path compression** then
  re-points every node on that path directly at the root, so the next `find`
  on any of them is one step.
* **union(a, b)**, **union by rank**: `rank` is an upper bound on a root's tree
  height. Hang the lower-rank root under the higher-rank one, so heights grow
  only when two equal ranks meet. The exact rule (it decides which root
  callers see):

  ```
  ra = find(a); rb = find(b); if ra == rb: return FALSE
  if rank[ra] < rank[rb]: parent[ra] = rb
  elif rank[ra] > rank[rb]: parent[rb] = ra
  else: parent[rb] = ra; rank[ra] += 1     # tie: the FIRST argument's root wins
  return TRUE
  ```
* A `set_size` per root makes `size_of` O(α(n)); a counter makes `count` O(1).
* **groups()**: find every element's root, then group the elements in
  ascending order, so each group is ascending and groups come out ordered by
  their smallest element.

## Complexity
| Operation | Time |
|---|---|
| `find`, `union`, `connected`, `size_of` | O(α(n)) amortised |
| `count` | O(1) |
| `groups` | O(n α(n) + n log n) |

α is the inverse Ackermann function: at most 4 for any input that fits in
memory, so effectively constant. Either trick alone gives O(log n).

## When to use / when not
* Kruskal's minimum spanning tree, connected components while edges arrive,
  cycle detection in undirected graphs, percolation, image segmentation,
  equivalence of variables in type inference.
* It cannot *split* sets or delete edges; for connectivity with deletions
  re-run a BFS/DFS on the graph instead.

## API
| Method | Returns |
|---|---|
| `DisjointSet$new(n)` | n singleton sets |
| `find(x)` | the root (integer); `tutorial_index_error` out of range |
| `union(a, b)` | `TRUE` if two sets were merged, `FALSE` if already together |
| `connected(a, b)` | `TRUE`/`FALSE` |
| `count()` | number of sets |
| `size_of(x)` | size of x's set |
| `groups()` | list of ascending integer vectors |

## Usage
```r
source("load_all.R")
ds <- DisjointSet$new(5)
ds$union(0, 1); ds$union(3, 4)
ds$connected(1, 0)    # TRUE
ds$find(1)            # 0: tie, so the first argument's root won
ds$count()            # 3
ds$groups()           # list(c(0, 1), 2, c(3, 4))
```

## Common mistakes
* **Union without find**: linking `a` under `b` instead of root under root
  breaks the forest.
* Incrementing the rank on every union instead of only on a tie.
* Returning `TRUE` (and decrementing the count) when a and b were already together.
* A recursive `find` with path compression overflows R's stack on long
  chains before they are compressed; this lesson's two-pass loop does not.

## How to run
[`disjoint_set.R`](disjoint_set.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/disjointset/disjoint_set.R
```

## Related lessons
* [Graph](../graph/README.md) and [BFS](../../algorithms/graphtraversal/bfs/README.md):
  an integration test checks that `groups()` matches BFS reachability.
* [Kruskal](../../algorithms/minimumspanningtree/README.md) uses union-find.
