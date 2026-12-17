# Bellman-Ford (`BellmanFord`)

Single-source shortest paths that, unlike Dijkstra, **allow negative edge weights**, and detect
negative cycles (where "shortest" stops making sense because looping lowers the cost forever).

## How it works
1. `dist[source] = 0`, every other distance is `null` (infinity, not reached yet).
2. **Relax** every arc: for `u → v` with weight `w`, if `dist[u]` is known and
   `dist[u] + w < dist[v]`, lower `dist[v]`. An undirected edge contributes both `u → v` and
   `v → u`.
3. Repeat step 2 up to `n - 1` times, stopping early when a round changes nothing. A shortest path
   without cycles has at most `n - 1` edges, and after round `k` every distance whose shortest
   path has ≤ `k` edges is correct.
4. One extra round: if anything still improves, a negative cycle is reachable from the source →
   `IllegalArgumentException`.

Unreachable vertices stay `null`, and we never relax **from** them: "infinity + (−5)" must stay
infinity. That is also why a negative cycle the source cannot reach is harmless (its vertices are
simply `null`). An undirected negative edge is itself a negative cycle (`u → v → u`).

## Complexity
| Time | Space |
|---|---|
| O(V · E) (O(E) per round when it converges early) | O(V) |

## When to use it
- Graphs with negative weights: currency exchange (log-rates; a negative cycle is an arbitrage),
  costs that can be refunds, difference constraints.
- Distance-vector routing (RIP) is a distributed Bellman-Ford.
- With non-negative weights, Dijkstra is much faster (O((V + E) log V)).

## Usage
```java
import algorithms.shortestpath.bellmanford.BellmanFord;

int[][] edges = {{0, 1, 4}, {0, 2, 5}, {1, 2, -3}, {2, 3, 2}};
BellmanFord.bellmanFord(5, edges, true, 0); // [0, 4, 1, 3, null]
```
Returns a `List<Long>`: the distance, or `null` for unreachable. `-1` cannot mean "unreachable"
here, because `-1` is a perfectly valid distance with negative weights.

## Common mistakes
- Relaxing from unreachable vertices with an "infinity" sentinel: `MAX + negative` looks like a
  real distance and can even overflow.
- Doing a single pass: correct only when edges happen to be listed in path order.
- Adding an undirected edge in one direction only (missing the `u → v → u` negative cycle).
- Reporting a negative cycle that the source cannot reach.

## How to run
`BellmanFord` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.shortestpath.bellmanford.BellmanFord
# or, without make:
mvn -q compile && java -cp target/classes algorithms.shortestpath.bellmanford.BellmanFord
```

## Related lessons
[dijkstra](../dijkstra/README.md), [floydwarshall](../floydwarshall/README.md),
[astar](../astar/README.md).
