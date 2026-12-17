# Disjoint-set union / union-find (`DisjointSet`)

## What it is
A structure that keeps the elements `0..n-1` split into disjoint groups and answers
two questions almost instantly while groups keep merging:

* `find(x)`: which group is `x` in (its **representative**, the root of its tree)?
* `union(a, b)`: merge the groups of `a` and `b`.

It is the engine of Kruskal's minimum spanning tree, of connected components in a
growing graph, of cycle detection in undirected graphs and of "group equivalent items".

## How it works
Each group is a tree of `parent` pointers; a root points to itself.

1. **find(x)**: follow `parent` until a root. **Path compression**: then point every
   node on that path straight at the root, so the next `find` is one step.
2. **union(a, b)** by **rank** (`rank` bounds a tree's height):
   ```
   ra = find(a); rb = find(b); if ra == rb: return False
   if rank[ra] < rank[rb]: parent[ra] = rb
   elif rank[ra] > rank[rb]: parent[rb] = ra
   else: parent[rb] = ra; rank[ra] += 1     # tie: the FIRST argument's root wins
   ```
   Hanging the shorter tree under the taller keeps every tree O(log n) tall even
   without compression. The exact tie rule decides which root `find` returns, so it
   is fixed (the shared fixtures compare roots).
3. Sizes are kept at the roots for `size_of`; `count` drops by one per successful union.

```
union(0,1), union(2,3), union(0,2):        0        rank[0] = 2
                                          / \
                                         1   2
                                             |
                                             3      find(3) then points 3 straight at 0
```

## Complexity
| Operation | Time |
|---|---|
| `find`, `union`, `connected`, `size_of` | O(α(n)) amortised (α < 5 for any real n) |
| `count` | O(1) |
| `groups` | O(n α(n)) here, O(n log n) bound with sorting |
| space | O(n) |

## API
| Method | Returns | Errors |
|---|---|---|
| `DisjointSet(n)` | n singletons | `ValueError` if `n < 0` |
| `find(x)` | root of `x`'s set | `IndexError` out of range |
| `union(a, b)` | `True` if merged, `False` if already together | `IndexError` |
| `connected(a, b)` | `bool` | `IndexError` |
| `count()` | number of sets | |
| `size_of(x)` | size of `x`'s set | `IndexError` |
| `groups()` | sets as ascending lists, ordered by smallest element | |

## When to use it
* Connectivity that only ever grows: Kruskal, percolation, image components,
  account merging, equivalence of variables in type inference.
* Not when edges are removed (union-find cannot split a set) or when you need the
  actual path between two elements (use BFS/DFS on a graph).

## Usage
```python
from datastructures.disjointset import DisjointSet

dsu = DisjointSet(6)
dsu.union(0, 1)
dsu.union(2, 3)
dsu.union(1, 3)
assert dsu.connected(0, 2) and not dsu.connected(0, 4)
assert dsu.count() == 3 and dsu.size_of(3) == 4
assert dsu.groups() == [[0, 1, 2, 3], [4], [5]]
assert dsu.union(3, 0) is False
```

## Common mistakes
* Linking `a` to `b` directly instead of root to root.
* Increasing the rank on every union instead of only on ties.
* Recursive `find` on a long chain (Python's recursion limit); this one is iterative.
* Decrementing the set count when the two elements were already together.

## How to run
Run the demo in `main()` at the end of `disjoint_set.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.disjointset.disjoint_set
```

## Related lessons
[graph](../graph/README.md), [connected components and Kruskal](../../algorithms/minimumspanningtree/README.md),
[bfs](../../algorithms/graphtraversal/bfs/README.md).
