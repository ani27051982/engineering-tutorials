# Prim's algorithm (`Prim`)

Minimum spanning tree (or forest) of an undirected weighted graph, grown from one vertex: always
add the cheapest edge that leaves the tree. This is the **lazy** version with a binary heap
(`PriorityQueue`).

## How it works
1. Put vertex 0 in the tree and push all its edges `(u, v, w)` onto a min-heap ordered by `w`.
2. Pop the cheapest edge `u → v`. If `v` is already in the tree, the entry is **stale** (a cheaper
   edge reached `v` first, or it is a self-loop): skip it. Otherwise keep the edge, add `v` to the
   tree and push `v`'s edges to vertices still outside.
3. When the heap is empty, the current component is spanned. Restart from the smallest vertex not
   yet in the forest, so a disconnected graph gets a spanning forest.

Every popped edge is the cheapest one crossing the cut between the tree and the rest, so by the
cut property it belongs to a minimum spanning tree. "Lazy" means old heap entries are not
removed (`PriorityQueue` has no decrease-key); skipping them on pop is cheaper than finding them.
Edges come out as `{u, v, w}` with `u` the endpoint already in the tree.

Ties are broken by the heap, so when several minimum spanning trees exist, Prim may pick a
different (equally cheap) edge set than Kruskal; the total weight is always the same.

## Complexity
| Time | Space |
|---|---|
| O(E log E) (= O(E log V)) | O(V + E) (the heap may hold every edge) |

With an adjacency matrix and a plain array instead of a heap Prim is O(V²), which is the best
choice for dense graphs.

## When to use it
- Dense graphs, or when you want the tree to grow from a particular vertex.
- Same applications as Kruskal: network design, clustering, approximating the travelling
  salesman problem (MST-based 2-approximation).

## Usage
```java
import algorithms.minimumspanningtree.prim.Prim;

Prim.prim(2, new int[][] {{0, 1, 9}, {1, 0, 4}, {0, 1, 6}}); // [[0, 1, 4]]
```

## Common mistakes
- Forgetting the stale-entry check: a vertex is added twice and the "tree" gets a cycle.
- Growing only from vertex 0: other components are silently left out.
- Pushing edges to vertices already in the tree (harmless with the stale check, but wasteful).

## How to run
`Prim` has a `main` that demonstrates this lesson and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=algorithms.minimumspanningtree.prim.Prim
# or, without make:
mvn -q compile && java -cp target/classes algorithms.minimumspanningtree.prim.Prim
```

## Related lessons
[kruskal](../kruskal/README.md), [dijkstra](../../shortestpath/dijkstra/README.md) (the same heap
loop, with path cost instead of edge cost).
