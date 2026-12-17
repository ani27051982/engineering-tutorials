# Floyd-Warshall (Rust)

`floyd_warshall` in [`mod.rs`](mod.rs); errors in [`../error.rs`](../error.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `shortestpath_floydwarshall`.

```bash
cd dsa/rust
cargo run --example shortestpath_floydwarshall    # or: make run EXAMPLE=shortestpath_floydwarshall
```

## What it is

All-pairs shortest paths in three nested loops. It is dynamic programming over the set of
allowed intermediate vertices: after processing `k`, `d[i][j]` is the shortest path from `i` to
`j` whose intermediate vertices are all in `0..=k`. Negative weights are fine; a negative cycle
shows up as a negative diagonal entry.

## How it works

1. `d[i][i] = 0`, everything else `None` (infinity).
2. Each edge sets `d[u][v] = min(d[u][v], w)` (both directions if undirected): parallel edges keep
   the cheapest, a positive self-loop never beats 0, a negative self-loop makes `d[u][u] < 0`.
3. For each `k` (the **outermost** loop), for each `i`, for each `j`:
   `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`, where `None` is +∞ and a sum with `None` is `None`.
   Row `k` itself does not change during step `k` (`d[k][k] = 0`), so the code reads a copy of it,
   which lets each row be updated with iterators.
4. If any `d[i][i] < 0`: `Err(ShortestPathError::NegativeCycle)` for the whole call, even if some
   vertices cannot reach the cycle (one simple rule).

```
edges 0→1 (5), 0→3 (10), 1→2 (3), 2→3 (1)
k = 1: d[0][2] = 5 + 3 = 8;  k = 2: d[0][3] = min(10, 8 + 1) = 9, d[1][3] = 4
row 0 = [0, 5, 8, 9]
```

## Complexity

| | |
|---|---|
| Time | Θ(V³) |
| Extra space | Θ(V²) for the matrix |

## When to use it

Small or dense graphs (a few hundred vertices) when you need every pair: distance tables between
cities, transitive closure (with booleans), detecting any negative cycle. For one source, or large
sparse graphs, run Dijkstra (or Bellman-Ford) per source instead.

## Usage

```rust
use dsa::algorithms::shortestpath::floydwarshall::floyd_warshall;

let edges = [(0, 1, 5), (0, 3, 10), (1, 2, 3), (2, 3, 1)];
let d = floyd_warshall(4, &edges, true)?;
assert_eq!(d[0], vec![Some(0), Some(5), Some(8), Some(9)]);
assert_eq!(d[3], vec![None, None, None, Some(0)]);
```

## Common mistakes

* Putting the `k` loop inside: paths through `k` are used before they are final (named bug
  `floyd_warshall_k_loop_is_outermost`).
* Initialising `d[u][v] = w` for every edge instead of the minimum: the last parallel edge wins.
* Representing infinity as `i64::MAX` and overflowing in `d[i][k] + d[k][j]`.
* Forgetting to check the diagonal for negative cycles.

## Related lessons

[bellmanford](../bellmanford/README.md) (row `s` equals Bellman-Ford from `s`, see the integration
test), [dijkstra](../dijkstra/README.md).
