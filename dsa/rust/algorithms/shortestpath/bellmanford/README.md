# Bellman-Ford (Rust)

`bellman_ford` in [`mod.rs`](mod.rs); errors in [`../error.rs`](../error.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `shortestpath_bellmanford`.

```bash
cd dsa/rust
cargo run --example shortestpath_bellmanford    # or: make run EXAMPLE=shortestpath_bellmanford
```

## What it is

Single-source shortest paths that work with **negative** edge weights, where Dijkstra's "the
closest unsettled vertex is final" argument breaks. Instead of settling vertices, it relaxes
every edge again and again. It also *detects* negative cycles reachable from the source, where
"shortest path" stops making sense (one more lap is always cheaper).

## How it works

1. Validate `source` and every endpoint first. Turn edges into arcs: `u → v`, plus `v → u` for an
   undirected edge (so a negative undirected edge is already a negative 2-cycle).
2. `dist[source] = 0`, everything else `None` (unreachable).
3. Repeat up to `n − 1` rounds: for every arc `u → v` of weight `w` in edge order, if `dist[u]` is
   known and `dist[u] + w` beats `dist[v]`, update `dist[v]`. Stop early after a round with no
   change. After round `k` every shortest path with at most `k` arcs is found, and a shortest
   path never needs more than `n − 1` arcs.
4. One extra round: if anything still improves, a negative cycle is reachable →
   `Err(ShortestPathError::NegativeCycle)`.

A negative cycle the source cannot reach is harmless: relaxation never starts from an unreachable
vertex, so those vertices stay `None`.

## Complexity

| | |
|---|---|
| Time | O(V · E) (early exit helps a lot in practice) |
| Extra space | O(V + E) for the distances and the arc list |

## When to use it

Graphs with negative weights (currency exchange with log-rates, costs with rebates, difference
constraints), detecting negative cycles (arbitrage), and distributed routing (distance-vector
protocols such as RIP are Bellman-Ford). With non-negative weights Dijkstra is much faster.

## Usage

```rust
use dsa::algorithms::shortestpath::bellmanford::bellman_ford;
use dsa::algorithms::shortestpath::error::ShortestPathError;

let edges = [(0, 1, 4), (0, 2, 5), (1, 2, -3), (2, 3, 2)];
assert_eq!(bellman_ford(5, &edges, true, 0)?, vec![Some(0), Some(4), Some(1), Some(3), None]);
assert_eq!(
    bellman_ford(2, &[(0, 1, 1), (1, 0, -2)], true, 0),
    Err(ShortestPathError::NegativeCycle)
);
```

`None` is "unreachable" (the fixtures write `null`): `-1` cannot be used here because it is a
real distance once weights can be negative.

## Common mistakes

* Relaxing from an unreachable vertex: "infinity + (−1)" looks finite and an unreachable negative
  cycle is wrongly reported (named bug `bellman_ford_never_relaxes_from_an_unreachable_vertex`).
* A single pass: correct only if the edges happen to be in path order (unit test
  `needs_several_rounds_when_edges_are_listed_backwards`).
* Adding an undirected edge in one direction only (named bug
  `bellman_ford_reports_undirected_negative_edge`).
* Using `-1` or `i64::MAX` as "infinity" and overflowing when adding.

## Related lessons

[dijkstra](../dijkstra/README.md), [floydwarshall](../floydwarshall/README.md) (all pairs),
[cycledetection](../../graphtraversal/cycledetection/README.md).
