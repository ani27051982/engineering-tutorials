# Cycle detection (Go)

Package `tutorials/dsa/algorithms/graphtraversal/cycledetection`, file
`cycle_detection.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphtraversal/cycledetection/demo
```

## What it is

Does a graph contain a cycle? For a directed graph that means a dependency
loop (no build order exists); for an undirected graph it means the graph is
not a forest. Graphs are multigraphs: self-loops and parallel edges are
allowed and count.

## How it works

**Directed: three colours.** White = unvisited, grey = on the current DFS
path, black = finished.

1. For every white vertex `s` in ascending order, run a DFS from it (a cycle
   need not be reachable from vertex 0).
2. On entering `u`, colour it grey. For each edge `u -> v`: grey `v` means
   `v` is on the current path, so the edge closes a cycle (a self-loop is the
   shortest case); white `v`: recurse.
3. On leaving `u`, colour it black. An edge to a black vertex is **not** a
   cycle: the diamond `0->1->3, 0->2->3` reaches 3 twice but has no cycle.

**Undirected: skip only the edge you came in by.**

1. Store, for each vertex, `(neighbour, edge index)` pairs.
2. DFS from every unseen vertex. When at `u` having arrived by edge `k`, look
   at every incident edge except `k`. If it leads to an already seen vertex,
   that is a second route there: a cycle.
3. Because the skip is by edge **index**, a second parallel edge `u-v` is not
   skipped and is (correctly) a cycle of length 2, and a self-loop meets `u`
   itself, which is seen.

## Complexity

| | Cost |
|---|---|
| Time | O(V + E) |
| Space | O(V + E) (adjacency lists, colours, recursion stack) |

## When to use it

* Dependency graphs (packages, build steps, spreadsheet formulas): a cycle
  means there is no valid order. If you also need the order, a topological
  sort detects the cycle for free.
* Undirected: "is this network a tree/forest?" Union-find over the edge list
  (cycle iff an edge joins two vertices already connected) gives the same
  answer and works on a stream of edges.

## API

```go
func HasCycle(n int, edges [][]int, directed bool) (bool, error)
```

Errors: the shared `graphutil` validation (`ErrInvalidSize`,
`ErrMalformedEdge`, `ErrVertexOutOfRange`). Weights are ignored.

## Usage

```go
steps := [][]int{{0, 1}, {1, 2}, {2, 3}}
cycledetection.HasCycle(4, steps, true)                         // false
cycledetection.HasCycle(4, append(steps, []int{3, 1}), true)    // true
```

## Common mistakes

* **Directed with a single visited flag**: any vertex reached twice (a
  diamond, a cross edge to a finished vertex) looks like a cycle.
* **Undirected, counting the parent edge**: every edge `u-v` looks like a
  cycle `u -> v -> u`.
* **Undirected, skipping the parent vertex**: misses parallel edges.
* **Starting only from vertex 0**: misses cycles in other components or not
  reachable from 0.

## Related lessons

[DFS](../dfs/README.md), [topological sort (DFS)](../../graphordering/topologicalsortdfs/README.md),
[connected components](../connectedcomponents/README.md),
[Kruskal](../../minimumspanningtree/kruskal/README.md) (union-find cycle test).
