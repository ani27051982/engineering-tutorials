// Package graph implements a weighted graph stored as adjacency lists, with
// breadth-first search, depth-first search, Dijkstra's shortest paths and
// Kahn's topological sort.
//
// Vertices are the integers 0..n-1. Traversal orders are deterministic
// because adjacency lists keep edges in insertion order; that is what lets
// the shared regression fixtures compare exact visit orders across six
// languages.
package graph

import (
	"container/heap"
	"errors"
	"fmt"

	"tutorials/dsa/datastructures/queue"
)

// Sentinel errors. Wrapped errors carry details; test with errors.Is.
var (
	// ErrInvalidSize is returned by New for a negative vertex count.
	ErrInvalidSize = errors.New("vertex count must be >= 0")
	// ErrVertexOutOfRange is returned when a vertex id is not in [0, n).
	ErrVertexOutOfRange = errors.New("vertex out of range")
	// ErrNegativeWeight is returned by Dijkstra when any edge weight is
	// negative, because the algorithm's greedy choice is then wrong.
	ErrNegativeWeight = errors.New("negative edge weight")
	// ErrNotDirected is returned by TopologicalSort on an undirected graph,
	// where a topological order is not defined.
	ErrNotDirected = errors.New("topological sort needs a directed graph")
)

// Edge is one entry of an adjacency list: an edge to vertex To with Weight.
type Edge struct {
	To     int
	Weight int
}

// Graph is a directed or undirected graph with weighted edges.
//
// Invariant: adj[u] lists u's outgoing edges in insertion order. An
// undirected edge {u, v} is stored as u->v AND v->u, appended to both lists
// at the moment it is added.
type Graph struct {
	adj      [][]Edge
	directed bool
}

// New returns a graph with n vertices and no edges.
//
// Complexity: O(n).
func New(n int, directed bool) (*Graph, error) {
	if n < 0 {
		return nil, fmt.Errorf("%w: got %d", ErrInvalidSize, n)
	}
	return &Graph{adj: make([][]Edge, n), directed: directed}, nil
}

// N returns the number of vertices.
func (g *Graph) N() int { return len(g.adj) }

// Directed reports whether edges are one-way.
func (g *Graph) Directed() bool { return g.directed }

// checkVertex returns ErrVertexOutOfRange (wrapped) unless 0 <= v < n.
func (g *Graph) checkVertex(v int) error {
	if v < 0 || v >= len(g.adj) {
		return fmt.Errorf("%w: %d not in [0, %d)", ErrVertexOutOfRange, v, len(g.adj))
	}
	return nil
}

// AddEdge adds an edge u->v with weight 1 (and v->u when undirected).
//
// Complexity: amortised O(1).
func (g *Graph) AddEdge(u, v int) error { return g.AddWeightedEdge(u, v, 1) }

// AddWeightedEdge adds an edge u->v with weight w (and v->u when undirected).
// Parallel edges and self-loops are allowed and kept as given.
//
// Complexity: amortised O(1).
func (g *Graph) AddWeightedEdge(u, v, w int) error {
	if err := g.checkVertex(u); err != nil {
		return err
	}
	if err := g.checkVertex(v); err != nil {
		return err
	}
	g.adj[u] = append(g.adj[u], Edge{To: v, Weight: w})
	if !g.directed {
		g.adj[v] = append(g.adj[v], Edge{To: u, Weight: w})
	}
	return nil
}

// Neighbors returns a copy of u's adjacency list, in insertion order.
//
// Complexity: O(deg(u)).
func (g *Graph) Neighbors(u int) ([]Edge, error) {
	if err := g.checkVertex(u); err != nil {
		return nil, err
	}
	return append([]Edge{}, g.adj[u]...), nil
}

// BFS returns the vertices reachable from source in breadth-first order:
// all vertices at distance 1, then distance 2, and so on.
//
// It uses the tutorial circular-buffer queue from datastructures/queue.
// A vertex is marked as seen when it is ENQUEUED, not when it is dequeued;
// marking late lets the same vertex enter the queue several times.
//
// Complexity: O(V + E) time, O(V) space.
func (g *Graph) BFS(source int) ([]int, error) {
	if err := g.checkVertex(source); err != nil {
		return nil, err
	}
	seen := make([]bool, len(g.adj))
	order := []int{}
	q := queue.New[int]()
	seen[source] = true
	q.Enqueue(source)
	for !q.IsEmpty() {
		u, _ := q.Dequeue() // cannot fail: the queue is not empty
		order = append(order, u)
		for _, e := range g.adj[u] {
			if !seen[e.To] {
				seen[e.To] = true
				q.Enqueue(e.To)
			}
		}
	}
	return order, nil
}

// DFS returns the vertices reachable from source in recursive depth-first
// pre-order, visiting neighbours in adjacency-list order.
//
// The recursion depth can reach V on a long path. Go grows goroutine stacks
// on demand, so this is fine for tutorial-sized graphs; for huge graphs an
// explicit stack avoids the deep recursion.
//
// Complexity: O(V + E) time, O(V) space.
func (g *Graph) DFS(source int) ([]int, error) {
	if err := g.checkVertex(source); err != nil {
		return nil, err
	}
	seen := make([]bool, len(g.adj))
	order := []int{}
	var visit func(u int)
	visit = func(u int) {
		seen[u] = true
		order = append(order, u) // pre-order: record before the children
		for _, e := range g.adj[u] {
			if !seen[e.To] {
				visit(e.To)
			}
		}
	}
	visit(source)
	return order, nil
}

// Dijkstra returns the shortest-path distance from source to every vertex,
// with -1 for vertices that cannot be reached. Weights must be >= 0.
//
// It uses a binary min-heap (container/heap) with "lazy deletion": instead of
// a decrease-key operation, a better distance pushes a new heap item, and
// stale items are skipped when popped.
//
// Complexity: O((V + E) log E) time, O(V + E) space.
func (g *Graph) Dijkstra(source int) ([]int, error) {
	if err := g.checkVertex(source); err != nil {
		return nil, err
	}
	for u, edges := range g.adj {
		for _, e := range edges {
			if e.Weight < 0 {
				return nil, fmt.Errorf("%w: %d->%d has weight %d", ErrNegativeWeight, u, e.To, e.Weight)
			}
		}
	}
	dist := make([]int, len(g.adj))
	for i := range dist {
		dist[i] = -1 // -1 doubles as "infinity" and as the unreachable marker
	}
	dist[source] = 0
	pq := &distHeap{{vertex: source, dist: 0}}
	for pq.Len() > 0 {
		item := heap.Pop(pq).(distItem)
		if item.dist > dist[item.vertex] {
			continue // stale entry: a shorter path was already settled
		}
		for _, e := range g.adj[item.vertex] {
			nd := item.dist + e.Weight
			if dist[e.To] == -1 || nd < dist[e.To] {
				dist[e.To] = nd
				heap.Push(pq, distItem{vertex: e.To, dist: nd})
			}
		}
	}
	return dist, nil
}

// distItem is a (vertex, tentative distance) pair stored in the heap.
type distItem struct {
	vertex, dist int
}

// distHeap implements heap.Interface as a min-heap ordered by dist.
type distHeap []distItem

func (h distHeap) Len() int           { return len(h) }
func (h distHeap) Less(i, j int) bool { return h[i].dist < h[j].dist }
func (h distHeap) Swap(i, j int)      { h[i], h[j] = h[j], h[i] }

// Push is called by container/heap; use heap.Push instead.
func (h *distHeap) Push(x any) { *h = append(*h, x.(distItem)) }

// Pop is called by container/heap; use heap.Pop instead.
func (h *distHeap) Pop() any {
	old := *h
	last := old[len(old)-1]
	*h = old[:len(old)-1]
	return last
}

// TopologicalSort returns an ordering of the vertices in which every edge
// u->v has u before v, using Kahn's algorithm. If the graph has a cycle no
// such order exists and the result is an empty slice.
//
// Determinism: the FIFO queue is seeded with the zero in-degree vertices in
// ascending id, and vertices are released in adjacency order.
//
// Complexity: O(V + E) time, O(V) space.
func (g *Graph) TopologicalSort() ([]int, error) {
	if !g.directed {
		return nil, ErrNotDirected
	}
	indegree := make([]int, len(g.adj))
	for _, edges := range g.adj {
		for _, e := range edges {
			indegree[e.To]++
		}
	}
	q := queue.New[int]()
	for v, d := range indegree {
		if d == 0 {
			q.Enqueue(v)
		}
	}
	order := make([]int, 0, len(g.adj))
	for !q.IsEmpty() {
		u, _ := q.Dequeue()
		order = append(order, u)
		for _, e := range g.adj[u] {
			indegree[e.To]--
			if indegree[e.To] == 0 {
				q.Enqueue(e.To)
			}
		}
	}
	// Vertices on a cycle never reach in-degree 0, so they are missing.
	if len(order) != len(g.adj) {
		return []int{}, nil
	}
	return order, nil
}
