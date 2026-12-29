# Topological sort, Kahn's algorithm (Go)

Package `tutorials/dsa/algorithms/graphordering/topologicalsortkahn`, file
`topological_sort_kahn.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphordering/topologicalsortkahn/demo
```

## What it is

An order of the vertices of a **directed** graph in which every edge `u -> v`
puts `u` before `v`. It exists exactly when the graph has no cycle (a DAG).
Kahn's algorithm repeatedly takes a vertex that nothing still points to.
The graph is given as plain inputs (`n`, `edges`); edges are always directed
and a weight in `[u, v, w]` is ignored.

## How it works

1. Build adjacency lists and count each vertex's in-degree.
2. Seed a FIFO queue (the tutorial circular buffer) with every in-degree-0
   vertex in **ascending id**.
3. Dequeue `u`, append it to the order, and for each edge `u -> v` (in list
   order) decrement `indegree[v]`; when it reaches 0, enqueue `v`.
4. If the order holds fewer than `n` vertices, the rest sit on a cycle
   or behind one (reachable from it): return an empty slice.

## Complexity

O(V + E) time, O(V + E) space.

## When to use it

* Build systems and package managers (compile dependencies first), course
  prerequisites, task scheduling, spreadsheet recalculation.
* Cycle detection in a directed graph comes for free.

## API

```go
func TopologicalSort(n int, edges [][]int) ([]int, error) // [] on a cycle
// errors: graphutil.ErrInvalidSize, ErrVertexOutOfRange, ErrMalformedEdge
```

## Usage

```go
order, _ := topologicalsortkahn.TopologicalSort(3, [][]int{{0, 1}, {1, 2}, {0, 2}}) // [0 1 2]
```

## Common mistakes

* **Seeding the queue in another order, or using a stack**: still a valid
  topological order, but not the one the shared fixtures expect.
* **Forgetting the cycle check** and returning a partial order as if it were
  complete.
* **Treating an undirected edge as two directed ones**: every edge becomes a
  2-cycle, so there is never an order.
