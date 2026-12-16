# Graphs (Go)

Package `tutorials/dsa/algorithms/graph`, file `graph.go`.

## What it is

A graph with vertices `0..n-1`, stored as **adjacency lists**: `adj[u]` is
the list of edges leaving `u`, each with a target and a weight. Lists keep
insertion order, and an undirected edge is appended to both endpoints' lists
when it is added. That makes every traversal order deterministic, so all six
languages produce the same visit order.

Algorithms:

* **BFS** (breadth-first search): visit by distance in edges, using the
  tutorial circular-buffer queue from `datastructures/queue`.
* **DFS** (depth-first search): recursive pre-order, neighbours in list order.
* **Dijkstra**: shortest distances with non-negative weights, using a binary
  heap (`container/heap`); unreachable vertices get `-1`.
* **Topological sort** (Kahn's algorithm): repeatedly take a vertex with no
  remaining incoming edges. The FIFO queue is seeded in ascending vertex id.
  A cycle leaves vertices behind, and the result is then an empty slice.

## When to use it

| Question | Algorithm |
|---|---|
| Fewest hops, level-by-level processing, reachability | BFS |
| Reachability, cycle detection, connected components, backtracking | DFS |
| Cheapest route with non-negative costs | Dijkstra |
| Order tasks that depend on each other (build systems, course plans) | topological sort |

## Complexity

V = vertices, E = edges.

| Operation | Time | Space |
|---|---|---|
| `New` | O(V) | O(V) |
| `AddEdge`, `AddWeightedEdge` | amortised O(1) | |
| `BFS`, `DFS`, `TopologicalSort` | O(V + E) | O(V) |
| `Dijkstra` | O((V + E) log E) | O(V + E) |

## API

```go
func New(n int, directed bool) (*Graph, error)        // ErrInvalidSize if n < 0
func (g *Graph) AddEdge(u, v int) error                // weight 1
func (g *Graph) AddWeightedEdge(u, v, w int) error
func (g *Graph) Neighbors(u int) ([]Edge, error)
func (g *Graph) BFS(source int) ([]int, error)
func (g *Graph) DFS(source int) ([]int, error)
func (g *Graph) Dijkstra(source int) ([]int, error)    // -1 = unreachable; ErrNegativeWeight
func (g *Graph) TopologicalSort() ([]int, error)       // [] on a cycle; ErrNotDirected
func (g *Graph) N() int
func (g *Graph) Directed() bool

var ErrInvalidSize, ErrVertexOutOfRange, ErrNegativeWeight, ErrNotDirected
```

Go has no default arguments, so the spec's `add_edge(u, v, w = 1)` becomes
two methods.

## Usage

```go
roads, _ := graph.New(4, false)
_ = roads.AddWeightedEdge(0, 1, 10)
_ = roads.AddWeightedEdge(0, 2, 3)
_ = roads.AddWeightedEdge(2, 1, 4)
dist, _ := roads.Dijkstra(0)
fmt.Println(dist) // [0 7 3 -1]
```

## Common mistakes

* **Marking BFS vertices as seen when dequeued** instead of when enqueued:
  the same vertex can enter the queue many times.
* **Dijkstra with negative weights**: the greedy "settle the closest vertex"
  step becomes wrong. Use Bellman-Ford instead; this package returns
  `ErrNegativeWeight`.
* **Not skipping stale heap entries** in lazy-deletion Dijkstra; it still
  terminates but does extra work and can relax edges from outdated distances.
* **Seeding Kahn's queue in a different order** (or using a stack): still a
  valid topological order, but not the one the shared fixtures expect.
* **Adding an undirected edge to one list only.**
