# Topological sort (DFS)

Order the vertices of a directed acyclic graph (DAG) so that every edge `u→v`
goes from earlier to later: courses before the courses that need them, build
steps before the steps that use their output. This version uses depth-first
search and reverses the order in which vertices finish.

File: [`topological-sort-dfs.js`](topological-sort-dfs.js) · API: `topologicalSortDfs(n, edges)` → order, or `[]` on a cycle

## How it works
1. All vertices WHITE. For `s = 0 .. n-1`, if `s` is white, DFS from it (neighbours in edge order).
2. Entering u: GREY. A GREY neighbour (still on the DFS path) is a back edge → cycle → return `[]`.
   A self-loop is such an edge.
3. When all of u's neighbours are done, u turns BLACK and is appended to `finished`.
4. Answer: `finished` reversed.

Why reversing works: for an edge `u→v`, v finishes before u (either v is explored inside u's DFS,
or it was finished earlier). Reversed, u comes before v.

```
course schedule: 5→2, 5→0, 4→0, 4→1, 2→3, 3→1
DFS 0: no out-edges, finishes        finished [0]
DFS 1: finishes                      finished [0, 1]
DFS 2 → 3 → (1 is black): 3, then 2  finished [0, 1, 3, 2]
DFS 4, DFS 5                         finished [0, 1, 3, 2, 4, 5]
reversed → [5, 4, 2, 3, 1, 0]
```

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (adjacency lists + recursion up to V deep) |

## When to use it
- Any dependency ordering (build systems, spreadsheets, course plans) when DFS is already at hand.
- [Kahn's algorithm](../topologicalsortkahn/README.md) gives a different valid order, is iterative
  (no recursion depth issue) and makes it easy to pick "smallest available first".
- Both detect cycles; both return `[]` for one here.

## Usage
```js
import { topologicalSortDfs } from './topological-sort-dfs.js';

topologicalSortDfs(6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]); // [5, 4, 2, 3, 1, 0]
topologicalSortDfs(3, []);                                              // [2, 1, 0]
topologicalSortDfs(2, [[0, 1], [1, 0]]);                                // [] (cycle)
```

## Common mistakes
- Returning the finish order without reversing it (that is a valid order of the REVERSED graph).
- Using pre-order (order of discovery): `0→2, 1→2` can list 2 before 1.
- Detecting cycles with a plain visited flag: a vertex reached twice in a DAG (diamond) looks like a
  cycle, and a cycle not reachable from 0 is missed if you only start at 0.

## How to run
`topological-sort-dfs.js` ends with a small `main()` demo that prints each step. It runs
only when the file is executed directly; importing it (as the tests and `index.js` do)
prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphordering/topologicalsortdfs/topological-sort-dfs.js
```

## Related lessons
[topologicalsortkahn](../topologicalsortkahn/README.md) · [dfs](../../graphtraversal/dfs/README.md) ·
[cycledetection](../../graphtraversal/cycledetection/README.md) · [kosaraju](../kosaraju/README.md) (also uses finish order)
