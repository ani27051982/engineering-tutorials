# Floyd-Warshall all-pairs shortest paths (Go)

Package `tutorials/dsa/algorithms/shortestpath/floydwarshall`, file
`floyd_warshall.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/shortestpath/floydwarshall/demo
```

## What it is

The shortest distance between **every pair** of vertices, as an `n x n`
matrix, in three nested loops. Negative edge weights are allowed; a negative
cycle anywhere makes the whole call fail. Unreachable pairs are `nil`.

## How it works

1. `d[i][i] = 0`; every other pair is unreachable.
2. Each edge `[u, v, w]` sets `d[u][v] = min(d[u][v], w)` (and `d[v][u]` when
   undirected). Parallel edges keep the cheapest; a positive self-loop never
   beats 0; a negative self-loop makes `d[u][u] < 0`.
3. For `k = 0 .. n-1` (outermost), for every `i`, `j` with both halves
   reachable: `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`.
4. If any `d[i][i] < 0`, there is a negative cycle: `ErrNegativeCycle`.

**Invariant.** After step `k`, `d[i][j]` is the shortest path from `i` to `j`
whose intermediate vertices all lie in `{0, ..., k}`. Step `k` only asks
"does going through `k` help?", using entries that are already optimal for
`{0, ..., k-1}`. That is why `k` must be the outermost loop.

## Complexity

| | Cost |
|---|---|
| Time | O(V^3) |
| Space | O(V^2) |

## When to use it

* All-pairs distances on small to medium dense graphs (a few hundred
  vertices): distance tables, transitive closure, graph diameter.
* Very short code, easy to get right.
* For sparse graphs, running Dijkstra from every vertex (O(V E log V)) is
  faster; with negative weights, Johnson's algorithm.

## API

```go
var ErrNegativeCycle error
func FloydWarshall(n int, edges [][]int, directed bool) ([][]*int, error) // nil = unreachable
```

Errors: the shared `graphutil` validation, `ErrNegativeCycle`.

## Usage

```go
roads := [][]int{{0, 1, 4}, {1, 2, 1}, {0, 2, 7}}
table, _ := floydwarshall.FloydWarshall(3, roads, false)
// *table[0][2] == 5 (0 -> 1 -> 2 beats the direct road of 7)
```

## Common mistakes

* **`k` not outermost** (`i, j, k` order): some pairs are finalised before
  their best intermediate vertex is considered.
* **Adding to "infinity"**: `MaxInt + w` overflows into a small or negative
  number. Skip unreachable entries instead.
* **Overwriting instead of `min`** when loading parallel edges.
* **Ignoring negative cycles**: the matrix is meaningless for every pair that
  can pass through one.

## Related lessons

[Dijkstra](../dijkstra/README.md), [Bellman-Ford](../bellmanford/README.md) (single source,
negative weights).
