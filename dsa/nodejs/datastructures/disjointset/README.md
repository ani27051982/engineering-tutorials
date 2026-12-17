# Disjoint set / union-find (`DisjointSet`)

A **disjoint-set forest** keeps elements `0..n-1` partitioned into groups and
answers two questions very fast: *are a and b in the same group?* and *merge
the groups of a and b*. Each group is a tree; its **root** is the group's
representative.

File: [`disjoint-set.js`](disjoint-set.js)

```
after union(0,1), union(2,3), union(1,3):

   0            parent: [0, 0, 0, 2, 4]
  / \           rank:   [2, 0, 1, 0, 0]
 1   2
     |          find(3) walks 3 -> 2 -> 0, then path compression
     3          points 3 straight at 0.
              4 (alone)
```

## How it works
1. Start: every element is its own root (`parent[x] = x`), rank 0, set count n.
2. **find(x)**: follow `parent` to the root. Then **path compression**: point every node
   on that path directly at the root, so later finds are one step.
3. **union(a, b)**: `ra = find(a)`, `rb = find(b)`; if equal, return false. Otherwise
   **union by rank** (rank = upper bound on tree height):
   - `rank[ra] < rank[rb]`: hang `ra` under `rb`;
   - `rank[ra] > rank[rb]`: hang `rb` under `ra`;
   - tie: hang `rb` under `ra` and increase `rank[ra]` (the FIRST argument's root wins).
4. Keep the size of each root's set, and the number of sets, as you merge.

With both tricks the amortized cost per operation is O(α(n)), where α is the
inverse Ackermann function: below 5 for any realistic n. Effectively constant.

## Complexity

| Operation | Time |
|---|---|
| `find`, `union`, `connected`, `sizeOf` | O(α(n)) amortized |
| `count` | O(1) |
| `groups` | O(n α(n)) |
| Space | O(n) |

## When to use it
- Kruskal's minimum spanning tree (does this edge join two different trees?).
- Connected components of a graph whose edges arrive over time (dynamic connectivity, only adding edges).
- Grouping equivalences: accounts merge, image regions, percolation, "friend circles".
- Not when you need to SPLIT groups again (union-find cannot undo a union cheaply)
  or list the members of one group quickly without a scan.

## API

| Method | Returns | Errors |
|---|---|---|
| `new DisjointSet(n)` | n singleton sets | `RangeError` if `n < 0` |
| `find(x)` | root of `x`'s set | `RangeError` if out of range |
| `union(a, b)` | `true` if two sets merged, `false` if already together | `RangeError` |
| `connected(a, b)` | boolean | `RangeError` |
| `count()` | number of sets | |
| `sizeOf(x)` | size of `x`'s set | `RangeError` |
| `groups()` | every set ascending, sets ordered by smallest element | |

## Usage

```js
import { DisjointSet } from './index.js';

const friends = new DisjointSet(5);
friends.union(0, 1);
friends.union(3, 4);
friends.connected(0, 1);  // true
friends.connected(1, 3);  // false
friends.count();          // 3
friends.groups();         // [[0, 1], [2], [3, 4]]
```

## Common mistakes
- Linking `a` under `b` instead of ROOT under ROOT: the trees stop being trees of sets.
- Incrementing the rank on every union instead of only on a tie.
- Decrementing the set count when `a` and `b` were already connected.
- Recursive `find` with path compression on a long chain can overflow the stack in
  JavaScript; this version is iterative (two passes).

## How to run
`disjoint-set.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node datastructures/disjointset/disjoint-set.js
```

## Related lessons
- [`../../algorithms/minimumspanningtree`](../../algorithms/minimumspanningtree/README.md): Kruskal uses union-find.
- [`../graph`](../graph/README.md) and [`../../algorithms/graphtraversal`](../../algorithms/graphtraversal/README.md): components by traversal instead.
- Integration test: `tests/integration/datastructures-disjointset-graph-components.test.js`.
- Regression bugs: `tests/regression/datastructures-disjointset-bugs.test.js`.
