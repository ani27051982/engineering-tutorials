# Kosaraju's algorithm (strongly connected components)

## What it is
Split a **directed** graph into strongly connected components (SCCs): maximal
groups in which every vertex can reach every other. Two DFS passes.

```python
kosaraju(n: int, edges: Iterable[Edge]) -> list[list[int]]
```

Result normalised: each SCC sorted, SCCs ordered by smallest vertex. A
self-loop does not merge anything; `n = 0` gives `[]`.

## How it works
1. **Pass 1:** DFS from `0, 1, ..., n−1` (skipping visited vertices) and record
   vertices in **finish** order.
2. Build the **transposed** graph (every edge reversed).
3. **Pass 2:** take vertices in **decreasing** finish time; each unassigned one
   starts a search on the transposed graph, and everything it reaches (and is
   unassigned) is one SCC.

Why it works: the last vertex to finish lies in a *source* SCC of the
condensation (the DAG you get by shrinking each SCC to one node). Reversing
the edges turns that SCC into a sink, so the second search cannot leak out of
it. Remove it and repeat.

Both passes use explicit stacks, so long cycles do not hit the recursion limit.

## Complexity
| Time | Space |
|---|---|
| O(V + E) | O(V + E) (the transposed graph) |

## When to use it
* Finding SCCs when simplicity matters more than a constant factor.
* 2-SAT, condensing a graph into a DAG, analysing dependency cycles.
* Tarjan does the same in one pass without the transposed graph.

## Usage
```python
from algorithms.graphordering.kosaraju import kosaraju

edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 5], [5, 3], [6, 5], [6, 7], [7, 6]]
assert kosaraju(8, edges) == [[0, 1, 2], [3, 4, 5], [6, 7]]
```

## Common mistakes
* Running pass 2 on the original graph: components leak into downstream SCCs.
* Processing pass 2 in increasing finish time.
* Using discovery order instead of finish order in pass 1.

## How to run
Run the demo in `main()` at the end of `kosaraju.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.graphordering.kosaraju.kosaraju
```

## Related lessons
[tarjan](../tarjan/README.md), [topologicalsortdfs](../topologicalsortdfs/README.md), [connectedcomponents](../../graphtraversal/connectedcomponents/README.md).
