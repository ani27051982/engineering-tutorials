# Depth-first search (DFS)

Go as deep as possible along one path before backing up. This is the recursive
**pre-order** version: record a vertex, then fully explore each neighbour in
adjacency order.

File: [`dfs.js`](dfs.js) · API: `dfs(n, edges, directed, source)` → visit order of the vertices reachable from `source`

## How it works
1. Build adjacency lists (edge insertion order) with `graphutil`.
2. `visit(u)`: mark `u` seen, append it to the order, then call `visit(v)` for each
   neighbour `v` of `u` that is not yet seen, in adjacency order.
3. Call `visit(source)`.

## Complexity
Time O(V + E), space O(V + E): adjacency lists plus a recursion depth of up to V.

## When to use it
- Reachability, connected components, cycle detection, topological order (DFS finish times).
- Exploring all paths or configurations (backtracking is DFS over a search tree).

## Usage
```js
import { dfs } from './dfs.js';

dfs(6, [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]], false, 0);   // [0, 1, 3, 4, 2, 5]
```

## Common mistakes
- Recursion on a path longer than ~10,000 vertices overflows Node's call stack;
  use an explicit stack (push neighbours in **reverse** order to keep the same visit order).
- Marking seen after the recursive calls: vertices get visited twice on cycles.
- An iterative version that pushes neighbours in forward order gives a different order than the recursive one.

## How to run
`dfs.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/graphtraversal/dfs/dfs.js
```
