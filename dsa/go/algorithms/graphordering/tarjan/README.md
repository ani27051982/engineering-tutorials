# Tarjan's strongly connected components (Go)

Package `tutorials/dsa/algorithms/graphordering/tarjan`, file `tarjan.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphordering/tarjan/demo
```

## What it is

Finds the **strongly connected components** of a directed graph (maximal
groups of vertices that all reach each other) in a **single** depth-first
search, using discovery numbers, "low-links" and an explicit stack. Same
answer as Kosaraju, without building the reversed graph.

## How it works

1. DFS from every undiscovered vertex `0..n-1`. On discovering `u`: set
   `index[u] = low[u] = counter++`, push `u` on the stack, mark it on-stack.
2. For each edge `u -> v`:
   * `v` undiscovered: recurse, then `low[u] = min(low[u], low[v])`;
   * `v` on the stack: `low[u] = min(low[u], index[v])`;
   * otherwise `v` is in a component already completed: ignore the edge.
3. After all edges: if `low[u] == index[u]`, nothing below `u` reaches above
   it, so `u` roots an SCC. Pop the stack down to and including `u`; those
   vertices are the component (clear their on-stack marks).
4. Normalise the groups (each sorted, groups ordered by smallest vertex).

`low[u]` is the oldest vertex still on the stack that `u`'s subtree can reach.
A vertex stays on the stack until its SCC is complete, which is why only
on-stack vertices may lower it.

## Complexity

| | Cost |
|---|---|
| Time | O(V + E), one DFS |
| Space | O(V) for index, low and the stack, besides the adjacency lists |

## When to use it

* The same problems as Kosaraju (mutual dependencies, condensation to a DAG,
  2-SAT), when you want one pass and no transposed graph.
* Tarjan emits SCCs in reverse topological order of the condensation, which
  some algorithms use directly.

## API

```go
func Tarjan(n int, edges [][]int) ([][]int, error) // normalised SCCs, never nil
```

Errors: the shared `graphutil` validation.

## Usage

```go
imports := [][]int{{0, 1}, {1, 2}, {2, 1}, {2, 3}}
tarjan.Tarjan(4, imports) // [[0] [1 2] [3]]
```

## Common mistakes

* **Lowering `low[u]` through a vertex that is no longer on the stack**: a
  cross edge into a finished component merges two SCCs that are not
  strongly connected.
* **Using `low[v]` instead of `index[v]` for back edges**: gives the same
  components but breaks the textbook invariant (and the articulation-point
  variant of the algorithm).
* **Forgetting the outer loop over all vertices**: misses components not
  reachable from vertex 0.

## Related lessons

[Kosaraju](../kosaraju/README.md), [topological sort (DFS)](../topologicalsortdfs/README.md),
[cycle detection](../../graphtraversal/cycledetection/README.md).
