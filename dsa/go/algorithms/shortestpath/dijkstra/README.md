# Dijkstra's shortest paths (Go)

Package `tutorials/dsa/algorithms/shortestpath/dijkstra`, file `dijkstra.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/shortestpath/dijkstra/demo
```

## What it is

The shortest distance from one source to every vertex in a graph whose edge
weights are **non-negative**. Unreachable vertices get `-1`. The graph is
given as plain inputs (`n`, `edges` of `[u, v]` = weight 1 or `[u, v, w]`,
`directed`, `source`); see `algorithms/graphutil`.

## How it works

1. Build adjacency lists; validate `source`; reject any negative weight with
   `ErrNegativeWeight`.
2. `dist[v] = -1` for all v, `dist[source] = 0`; push `(source, 0)` on a
   binary min-heap (`container/heap`).
3. Pop the closest `(u, d)`. If `d > dist[u]` the entry is stale (a shorter
   path was already found): skip it.
4. Otherwise relax every edge `u -> v` with weight `w`: if `v` is unseen or
   `d + w < dist[v]`, set `dist[v] = d + w` and push `(v, dist[v])`.
5. Repeat until the heap is empty.

Pushing duplicates and skipping stale ones ("lazy deletion") replaces the
decrease-key operation that `container/heap` does not offer directly.

## Complexity

O((V + E) log E) time, O(V + E) space.

## When to use it

* Road maps, network routing, any "cheapest route" with non-negative costs.
* Unweighted graphs: plain BFS is simpler and O(V + E).
* Negative weights: Bellman-Ford. All pairs: Floyd-Warshall. A good distance
  estimate to the goal: A*.

## API

```go
var ErrNegativeWeight error
func Dijkstra(n int, edges [][]int, directed bool, source int) ([]int, error) // -1 = unreachable
```

## Usage

```go
roads := [][]int{{0, 1, 10}, {0, 2, 3}, {2, 1, 4}}
dist, _ := dijkstra.Dijkstra(4, roads, false, 0) // [0 7 3 -1]
```

## Common mistakes

* **Negative weights**: the greedy "settle the closest vertex" step becomes
  wrong. This package refuses them.
* **Not skipping stale heap entries**: still terminates but does extra work.
* **Using 0 or MaxInt as "infinity"** and then adding a weight to it
  (overflow), or confusing it with a real distance.
