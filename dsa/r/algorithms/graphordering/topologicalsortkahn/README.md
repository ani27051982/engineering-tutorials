# Topological sort, Kahn's algorithm (R)

File: [`topological_sort_kahn.R`](topological_sort_kahn.R) · function
`topological_sort_kahn(n, edges)`

## What it is
An order of the vertices of a directed graph in which every edge u → v has
u before v ("do the prerequisites first"). It exists exactly when the graph
has no cycle (a DAG).

## How it works
1. Count the in-degree (number of incoming edges) of every vertex.
2. Seed a FIFO queue (the tutorial `Queue`) with all vertices of in-degree 0
   **in ascending id**, so the result is deterministic and the same in all
   six languages.
3. Dequeue a vertex, output it, and "remove" its outgoing edges by
   decrementing the in-degree of each target; a target that reaches 0 is enqueued.
4. If fewer than n vertices were output, the rest sit on a cycle or behind
   one (reachable from it): return an empty vector.

## Complexity
O(V + E) time, O(V) extra space.

## When to use it
Build systems and package managers (dependency order), course
prerequisites, spreadsheet recalculation, task scheduling; also as a cycle
check for a directed graph.

## API
`topological_sort_kahn(n, edges)`: integer vector of all `n` vertices, or
`integer(0)` when there is a cycle. Edges are always directed.

## Usage
```r
source("load_all.R")
topological_sort_kahn(4, list(c(2, 0), c(0, 1), c(3, 1)))   # 2 3 0 1
topological_sort_kahn(2, list(c(0, 1), c(1, 0)))           # integer(0): a cycle
```

## Common mistakes
* Forgetting that the order is not unique; without the ascending seed and
  FIFO queue, two correct programs print different orders.
* Returning a partial order when there is a cycle instead of signalling it.
* Running it on an undirected graph, where every edge is a 2-cycle.

## How to run
[`topological_sort_kahn.R`](topological_sort_kahn.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/graphordering/topologicalsortkahn/topological_sort_kahn.R
```
