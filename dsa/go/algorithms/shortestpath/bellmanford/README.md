# Bellman-Ford shortest paths (Go)

Package `tutorials/dsa/algorithms/shortestpath/bellmanford`, file
`bellman_ford.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/shortestpath/bellmanford/demo
```

## What it is

Single-source shortest distances that, unlike Dijkstra, allow **negative
edge weights**, and that detect a **negative cycle** (a loop you could go
round forever to make a path cheaper). Unreachable vertices get `nil`,
because `-1` is a perfectly real distance once weights can be negative.

## How it works

1. Validate the graph and the source. Turn each edge into an arc `u -> v`;
   an undirected edge gives both `u -> v` and `v -> u` (so a negative
   undirected edge is a negative cycle by itself).
2. `dist[source] = 0`; every other vertex is unreached.
3. Repeat up to `n - 1` rounds: relax every arc in edge order: if `u` is
   reached and (`v` is unreached or `dist[u] + w < dist[v]`), set
   `dist[v] = dist[u] + w`. Stop early after a round with no change.
4. Run one more round. If anything still improves, a negative cycle is
   reachable from the source: return `ErrNegativeCycle`.

Why `n - 1` rounds: after round `k`, every vertex whose shortest path uses at
most `k` edges has its final distance, and a shortest path without a cycle
has at most `n - 1` edges. A negative cycle that the source cannot reach
never gets relaxed (its vertices stay unreached) and is ignored.

## Complexity

| | Cost |
|---|---|
| Time | O(V * E) (O(E) when the early exit triggers after one round) |
| Space | O(V + E) |

## When to use it

* Graphs with negative weights: currency exchange (log of rates), costs
  with rebates, difference constraints.
* Detecting arbitrage / negative cycles.
* Distance-vector routing (RIP) is distributed Bellman-Ford.
* With non-negative weights, Dijkstra is much faster.

## API

```go
var ErrNegativeCycle error
func BellmanFord(n int, edges [][]int, directed bool, source int) ([]*int, error) // nil = unreachable
```

Errors: the shared `graphutil` validation, `ErrNegativeCycle`.

## Usage

```go
legs := [][]int{{0, 1, 4}, {0, 2, 5}, {1, 2, -3}, {2, 3, 2}}
dist, err := bellmanford.BellmanFord(5, legs, true, 0)
// *dist[2] == 1 (0 -> 1 -> 2), dist[4] == nil (unreachable)
```

## Common mistakes

* **Relaxing from an unreachable vertex**: "infinity" plus a negative weight
  becomes a finite (wrong) distance, and an unreachable negative cycle is
  reported as an error.
* **Only one pass**: works only when the edges happen to be listed in path
  order.
* **Forgetting that an undirected negative edge is a negative cycle.**
* **Using -1 or MaxInt as "unreachable"**: -1 is a real distance and MaxInt
  overflows when a weight is added.

## Related lessons

[Dijkstra](../dijkstra/README.md) (faster, non-negative weights only),
[Floyd-Warshall](../floydwarshall/README.md) (all pairs), [A*](../astar/README.md).
