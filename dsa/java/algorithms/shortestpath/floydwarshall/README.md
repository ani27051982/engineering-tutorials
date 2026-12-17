# Floyd-Warshall (`FloydWarshall`)

**All-pairs** shortest paths with a three-line dynamic program. Negative weights are allowed;
negative cycles are reported.

## How it works
1. `d[i][i] = 0`, everything else `null` (no path). For each edge, `d[u][v] = min(d[u][v], w)`
   (both directions if undirected): parallel edges keep the cheapest, a positive self-loop never
   beats 0, a negative self-loop makes `d[u][u] < 0`.
2. For `k = 0 .. n-1` (**outermost**), for every `i`, `j`:
   `d[i][j] = min(d[i][j], d[i][k] + d[k][j])`, treating `null` as infinity (skipped).
   After round `k`, `d[i][j]` is the shortest path whose intermediate stops are all in `0..k`.
   That is why `k` must be the outer loop: round `k` needs every pair from round `k - 1`.
3. If any `d[i][i] < 0`, some cycle has negative weight → `IllegalArgumentException` for the whole
   call (one simple rule, even if some vertices cannot reach the cycle).

## Complexity
| Time | Space |
|---|---|
| O(V³) | O(V²) |

## When to use it
- Small, dense graphs where you need **every** pair: routing tables, the "distance matrix" of a
  few hundred locations, transitive closure (with booleans instead of sums).
- Sparse graphs with many vertices: run Dijkstra from every vertex (O(V (V + E) log V)) or
  Johnson's algorithm instead.

## Usage
```java
import algorithms.shortestpath.floydwarshall.FloydWarshall;

Long[][] d = FloydWarshall.floydWarshall(3, new int[][] {{0, 1, 4}, {1, 2, -2}, {0, 2, 3}}, true);
// [[0, 4, 2], [null, 0, -2], [null, null, 0]]
```
Returns `Long[][]`; `null` means unreachable, and `n = 0` gives an empty matrix.

## Common mistakes
- Putting the `k` loop inside: paths with several intermediate stops are missed.
- Using `Long.MAX_VALUE` as infinity and adding to it (overflow), or `MAX + negative` turning
  "no path" into a fake distance.
- Initialising `d[u][v] = w` instead of the minimum: the last parallel edge wins.
- Forgetting to check the diagonal for negative cycles.

## How to run
`FloydWarshall` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.shortestpath.floydwarshall.FloydWarshall
# or, without make:
mvn -q compile && java -cp target/classes algorithms.shortestpath.floydwarshall.FloydWarshall
```

## Related lessons
[dijkstra](../dijkstra/README.md), [bellmanford](../bellmanford/README.md) (row `s` of the
matrix equals Bellman-Ford from `s`).
