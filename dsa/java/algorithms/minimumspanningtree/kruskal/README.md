# Kruskal's algorithm (`Kruskal`)

Minimum spanning tree (or forest) of an undirected weighted graph: the cheapest set of edges that
connects every vertex that can be connected. Kruskal looks at edges from cheapest to most
expensive and keeps each one that joins two **different** components, tracked with union-find.

## How it works
1. Fill in missing weights (1) and **stable-sort** the edges by weight: among equal weights the
   earlier input edge comes first, so the result is deterministic. (`List.sort` on objects is
   guaranteed stable in Java.)
2. Start with every vertex in its own set (`UnionFind`, union by rank + path compression).
3. For each edge `u – v` in sorted order: if `union(u, v)` succeeds (different sets), keep the
   edge; otherwise it would close a cycle, skip it. Self-loops are always skipped.
4. Stop early once `n - 1` edges are kept. The result lists the kept edges in acceptance order,
   each `{u, v, w}` exactly as given in the input (orientation unchanged).

Why greedy is right (**cut property**): for any split of the vertices into two groups, the
cheapest edge crossing the split belongs to some minimum spanning tree. When Kruskal keeps edge
`u – v`, every cheaper edge has already been considered, so `u – v` is the cheapest edge leaving
`u`'s component.

A disconnected graph is not an error: the result is a spanning **forest** with
`n - components` edges. Negative weights are fine.

## Complexity
| Time | Space |
|---|---|
| O(E log E) for the sort + O(E α(V)) for union-find | O(V + E) |

## When to use it
- Network design: cheapest cabling, pipelines, road repair that keeps every town connected.
- Clustering: stop before the last `k - 1` merges to get `k` clusters (single linkage).
- Sparse graphs or edges that arrive already sorted. On dense graphs Prim with an array is
  O(V²) and can be faster.

## Usage
```java
import algorithms.minimumspanningtree.kruskal.Kruskal;

int[][] edges = {{0, 1, 2}, {0, 3, 6}, {1, 2, 3}, {1, 3, 8}, {1, 4, 5}, {2, 4, 7}, {3, 4, 9}};
Kruskal.kruskal(5, edges); // [[0, 1, 2], [1, 2, 3], [1, 4, 5], [0, 3, 6]], total 16
```

## Common mistakes
- An unstable sort: with equal weights a different (equally cheap) tree comes out, so results
  differ between runs or languages.
- Checking "is v already in the tree?" instead of "are u and v in the same component?": that is
  only valid when growing a single tree (Prim).
- Union-find without path compression or union by rank: long chains make it O(V) per query.
- Accepting a negative self-loop because it is the cheapest edge.

## How to run
`Kruskal` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.minimumspanningtree.kruskal.Kruskal
# or, without make:
mvn -q compile && java -cp target/classes algorithms.minimumspanningtree.kruskal.Kruskal
```

## Related lessons
[prim](../prim/README.md), [connectedcomponents](../../graphtraversal/connectedcomponents/README.md),
[cycledetection](../../graphtraversal/cycledetection/README.md),
[disjointset](../../../datastructures/disjointset/README.md) (union-find as a data structure).
