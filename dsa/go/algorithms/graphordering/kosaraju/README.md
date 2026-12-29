# Kosaraju's strongly connected components (Go)

Package `tutorials/dsa/algorithms/graphordering/kosaraju`, file `kosaraju.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphordering/kosaraju/demo
```

## What it is

In a directed graph, a **strongly connected component** (SCC) is a maximal
group of vertices that can all reach each other. Shrinking every SCC to one
node always leaves a DAG (the *condensation*). Kosaraju's algorithm finds the
SCCs with two depth-first searches.

## How it works

1. **Pass 1, original graph.** DFS from every unvisited vertex `0..n-1`;
   append each vertex to `finish` when its DFS call ends.
2. **Transpose** the graph: every edge `u -> v` becomes `v -> u`.
3. **Pass 2, transposed graph.** Take vertices in **decreasing** finish time;
   from each one not yet assigned, run a DFS that only visits unassigned
   vertices. Everything it reaches is one SCC.
4. Normalise the groups (each sorted, groups ordered by smallest vertex).

**Why it works.** The vertex that finishes last sits in a component that no
other component can reach (a source of the condensation). Reversing all edges
turns that source into a sink, so a DFS from it in the transposed graph is
trapped inside its own component. Remove it and repeat: the next vertex by
finish time is again in a source of what remains.

## Complexity

| | Cost |
|---|---|
| Time | O(V + E) (two DFS passes, one transpose) |
| Space | O(V + E) (the transposed graph) |

## When to use it

* Finding cycles of mutual dependency (packages, spreadsheet cells, social
  "everyone follows everyone"), condensing a graph to a DAG, 2-SAT.
* Kosaraju is the easiest SCC algorithm to explain and prove; Tarjan does it
  in one pass without building the transposed graph.

## API

```go
func Kosaraju(n int, edges [][]int) ([][]int, error) // normalised SCCs, never nil
```

Errors: the shared `graphutil` validation.

## Usage

```go
links := [][]int{{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 3}}
kosaraju.Kosaraju(5, links) // [[0 1 2] [3 4]]
```

## Common mistakes

* **Pass 2 on the original graph**: the DFS from a source component flows
  downstream and swallows other components.
* **Pass 2 in increasing finish time**: the vertex that finishes first need
  not sit in a source component of the original graph, so its DFS on the
  transposed graph can leak into other components.
* **Recording pre-order instead of finish order in pass 1.**

## Related lessons

[Tarjan](../tarjan/README.md) (one-pass SCCs), [topological sort (DFS)](../topologicalsortdfs/README.md)
(the same finish order), [connected components](../../graphtraversal/connectedcomponents/README.md)
(undirected version).
