# Topological sort by DFS (Go)

Package `tutorials/dsa/algorithms/graphordering/topologicalsortdfs`, file
`topological_sort_dfs.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphordering/topologicalsortdfs/demo
```

## What it is

A **topological order** of a directed graph lists every vertex so that each
edge `u -> v` has `u` before `v`: a valid order for tasks with prerequisites.
It exists exactly when the graph has no cycle (a DAG). This version uses
depth-first search; the [Kahn version](../topologicalsortkahn/README.md) uses
in-degrees and a queue. Both return `[]` for a graph with a cycle.

## How it works

1. Colour every vertex white (unvisited).
2. For `s = 0, 1, ..., n-1` that is still white: DFS from `s`, visiting
   neighbours in edge order.
3. Entering `u`: colour it grey (on the current path). For each edge
   `u -> v`: grey `v` is a back edge, so there is a cycle: return `[]`;
   white `v`: recurse.
4. Leaving `u`: colour it black and append it to `post`.
5. Answer: `post` reversed.

**Why reversed post-order works.** For any edge `u -> v` in a DAG, `v`
finishes before `u`: either the DFS reaches `v` from `u` (so `v` finishes
first), or `v` was already finished (black). It can never be grey, because
that would be a cycle. So in reversed finish order `u` comes before `v`.

## Complexity

| | Cost |
|---|---|
| Time | O(V + E) |
| Space | O(V + E) (adjacency lists, colours, recursion stack) |

## When to use it

* Build systems, package managers, spreadsheet recalculation, course
  planning: anything with "must come before".
* DFS is the natural choice when you already run a DFS (cycle detection,
  SCCs); Kahn's algorithm is iterative and makes it easy to pick, for
  example, the smallest available vertex next.

## API

```go
func TopologicalSort(n int, edges [][]int) ([]int, error) // [] on a cycle
```

Errors: the shared `graphutil` validation.

## Usage

```go
rules := [][]int{{0, 1}, {2, 1}, {2, 3}} // socks->shoes, trousers->shoes, trousers->belt
topologicalsortdfs.TopologicalSort(4, rules) // [2 3 0 1]
```

## Common mistakes

* **Forgetting to reverse** the post-order: you get a valid order of the
  *reversed* graph.
* **Pre-order instead of post-order**: wrong as soon as a vertex is reached
  before its other prerequisites.
* **A single visited flag**: cannot tell a back edge (cycle) from an edge to a
  finished vertex, so cycles go unnoticed (or every diamond looks cyclic).
* **Only starting from vertex 0**: misses vertices and cycles elsewhere.

## Related lessons

[Topological sort (Kahn)](../topologicalsortkahn/README.md),
[cycle detection](../../graphtraversal/cycledetection/README.md), [DFS](../../graphtraversal/dfs/README.md),
[Kosaraju](../kosaraju/README.md) (uses DFS finish order too).
