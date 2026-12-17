# Disjoint set / union-find (`DisjointSet`)

Keeps the elements `0..n-1` partitioned into disjoint sets and answers two questions almost in
O(1): *are a and b in the same set?* (`find`/`connected`) and *merge their sets* (`union`). It is
the tool for dynamic connectivity: Kruskal's minimum spanning tree, connected components,
cycle detection in undirected graphs, grouping equivalent items.

## How it works
Each set is a tree in a `parent` array; the root (`parent[r] == r`) is the set's
representative.
1. `find(x)`: follow `parent` up to the root. **Path compression**: afterwards point every node
   on that path directly at the root, so the next `find` is one step.
2. `union(a, b)`: find both roots; if equal, return `false` (count unchanged). Otherwise
   **union by rank**: `rank` is an upper bound on a tree's height; hang the root with the
   smaller rank under the other. On a tie, `b`'s root goes under `a`'s root (the first argument
   wins) and that rank grows by one: the only way a tree gets taller.
3. `size[root]` is maintained on every union, so `sizeOf` is a `find` plus a lookup.
4. `groups()` visits 0..n-1 in order; the first time a root is met, its set starts a new group,
   so the groups come out ascending and ordered by their smallest element without sorting.

```
union(0,1) union(2,3)  union(0,2)             find(3) with path compression
  0     2                 0                       0
  |     |               /   \                  / | \
  1     3              1     2                1  2  3
                             |
                             3
```

## Complexity
| Operation | Time |
|---|---|
| `find`, `union`, `connected`, `sizeOf` | O(α(n)) amortised (α = inverse Ackermann, ≤ 4 in practice) |
| `count` | O(1) |
| `groups` | O(n α(n)) |
| Space | O(n) |
Union by rank alone gives O(log n); path compression alone gives O(log n) amortised; together
they give O(α(n)).

## When to use it
- Edges arrive and you need connectivity as you go (Kruskal, percolation, image segmentation,
  "accounts merge").
- Not when sets must be split again (union-find cannot undo a union) or when you need the actual
  path between two vertices (use BFS/DFS).

## API
| Method | Behaviour |
|---|---|
| `new DisjointSet(n)` | n singletons; `IllegalArgumentException` if `n < 0` |
| `find(x)` | root of x's set |
| `union(a, b)` | `true` if two sets merged |
| `connected(a, b)`, `sizeOf(x)`, `count()` | |
| `groups()` | every set ascending, sets ordered by smallest element |
Out-of-range elements throw `IndexOutOfBoundsException`.

## Usage
```java
DisjointSet s = new DisjointSet(5);
s.union(0, 1);
s.union(3, 4);
s.connected(1, 0);       // true
s.union(1, 0);           // false: already together
s.groups();              // [[0, 1], [2], [3, 4]]
```

## Common mistakes
- Linking `a` under `b` directly instead of linking their **roots**.
- Incrementing the rank on every union, not just on ties.
- Recursive `find` on a long chain overflowing the stack (this version is iterative).
- Decrementing the set count when the two elements were already connected.

## How to run
`DisjointSet` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=datastructures.disjointset.DisjointSet
# or, without make:
mvn -q compile && java -cp target/classes datastructures.disjointset.DisjointSet
```

## Related lessons
[graph](../graph/README.md), the minimum spanning tree category
([kruskal](../../algorithms/minimumspanningtree/README.md)).
