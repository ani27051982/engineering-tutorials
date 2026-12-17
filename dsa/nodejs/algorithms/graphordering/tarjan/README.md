# Tarjan's algorithm (strongly connected components)

Finds all strongly connected components of a directed graph in a single
depth-first search, using discovery indices, "low-link" values and an explicit stack.

File: [`tarjan.js`](tarjan.js) · API: `tarjan(n, edges)` → normalised SCCs (each sorted, ordered by smallest vertex)

## How it works
1. DFS from every unvisited vertex 0..n-1. On entering u: `index[u] = low[u] = counter++`,
   push u on the stack, mark it on-stack.
2. For each neighbour v:
   - unvisited: recurse, then `low[u] = min(low[u], low[v])`;
   - visited AND on the stack: `low[u] = min(low[u], index[v])`;
   - visited and NOT on the stack: ignore (v's SCC is already complete).
3. After the neighbours: if `low[u] === index[u]`, u is the root of an SCC: pop the stack down to
   and including u; those vertices are one SCC.
4. Normalise the SCCs for output.

`low[u]` is the earliest-discovered vertex that u's DFS subtree can get back to while staying
inside unfinished SCCs. If that is u itself, nothing below u connects further up, so u closes an SCC.

```
0→1→2→0, 2→3, 3→4→5→3
DFS 0,1,2 (low 0), then 3,4,5 (low 3): 5 finishes the SCC {3,4,5} at 3; back at 0 → {0,1,2}
```

## Complexity
| Time | Space |
|---|---|
| O(V + E), one DFS | O(V + E) (no transposed graph needed) |

## When to use it
- Same uses as [Kosaraju](../kosaraju/README.md), with one pass and no transposed copy.
- SCCs come out in reverse topological order of the condensation, handy for 2-SAT.
- The same low-link idea finds bridges and articulation points in undirected graphs.

## Usage
```js
import { tarjan } from './tarjan.js';

tarjan(8, [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 5], [5, 3], [6, 5], [6, 7], [7, 6]]);
// [[0, 1, 2], [3, 4, 5], [6, 7]]
tarjan(0, []);   // []
```

## Common mistakes
- Updating `low[u]` from a visited vertex that is no longer on the stack: two separate SCCs merge
  (e.g. "two cycles joined one way").
- Using `low[v]` instead of `index[v]` for a back edge: works here but is not the classic invariant
  and breaks the bridges/articulation-point variant.
- Forgetting to clear the on-stack flag when popping.

## How to run
`tarjan.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphordering/tarjan/tarjan.js
```

## Related lessons
[kosaraju](../kosaraju/README.md) (same output) · [dfs](../../graphtraversal/dfs/README.md) ·
[topologicalsortdfs](../topologicalsortdfs/README.md)
