# Bipartite check (Go)

Package `tutorials/dsa/algorithms/graphtraversal/bipartitecheck`, file
`bipartite_check.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/graphtraversal/bipartitecheck/demo
```

## What it is

A graph is **bipartite** when its vertices can be split into two sides so
that every edge goes between the sides (equivalently: it can be coloured with
two colours, or it has no cycle of odd length). Examples: students and
courses, jobs and machines, two teams that only play each other. Edges are
treated as undirected; a self-loop makes a graph non-bipartite.

## How it works

1. Build undirected adjacency lists; every vertex starts uncoloured.
2. For `s = 0, 1, ..., n-1`: if `s` is uncoloured, give it colour 0 and BFS
   from it.
3. For each edge `u - v` seen from `u`: uncoloured `v` gets `1 - colour[u]`
   and is enqueued; `v` with the **same** colour as `u` means an odd cycle (or
   a self-loop): not bipartite, return `[]`.
4. If every component finishes, the colours are a valid 2-colouring.

**Canonical colouring.** A connected bipartite component has exactly two
2-colourings (swap the colours). Giving each component's smallest vertex
colour 0 picks one, whatever traversal you use, so results can be compared
exactly.

## Complexity

| | Cost |
|---|---|
| Time | O(V + E) |
| Space | O(V) colours and queue, plus O(V + E) adjacency lists |

## When to use it

* Two-sided matching problems (before running a matching algorithm).
* Scheduling or seating with "these two must be apart" constraints when two
  groups suffice.
* Detecting odd cycles.
* Three or more colours is graph colouring, which is NP-hard in general.

## API

```go
func IsBipartite(n int, edges [][]int) (bool, error)
func BipartiteColoring(n int, edges [][]int) ([]int, error) // [] when not bipartite (and when n == 0)
```

Errors: the shared `graphutil` validation.

## Usage

```go
games := [][]int{{0, 1}, {1, 2}, {2, 3}, {3, 0}}
bipartitecheck.IsBipartite(4, games)       // true
bipartitecheck.BipartiteColoring(4, games) // [0 1 0 1]
```

## Common mistakes

* **Checking only the component of vertex 0**: an odd cycle elsewhere is
  missed.
* **Reading `[]` as "not bipartite"** without looking at `n`: the empty graph
  also colours to `[]`.
* **Ignoring self-loops**: an edge `u - u` joins a vertex to its own colour.

## Related lessons

[BFS](../bfs/README.md), [connected components](../connectedcomponents/README.md),
[cycle detection](../cycledetection/README.md).
