// Package dijkstra implements Dijkstra's single-source shortest paths with a
// binary heap, on a graph given as plain inputs (n, edges, directed, source);
// see algorithms/graphutil.
//
// Author: Animesh Kumar Dubey
package dijkstra

import (
	"container/heap"
	"errors"
	"fmt"

	"tutorials/dsa/algorithms/graphutil"
)

// ErrNegativeWeight is returned when any edge weight is negative, because
// the algorithm's greedy "settle the closest vertex" step is then wrong.
var ErrNegativeWeight = errors.New("negative edge weight")

// Dijkstra returns the shortest-path distance from source to every vertex,
// with -1 for vertices that cannot be reached. Edges given as [u, v] weigh 1.
// Weights must be >= 0.
//
// It uses a binary min-heap (container/heap) with "lazy deletion": instead of
// a decrease-key operation, a better distance pushes a new heap item, and
// stale items are skipped when popped.
//
// Errors: ErrNegativeWeight, those of graphutil.BuildAdjacency, and
// graphutil.ErrVertexOutOfRange for a bad source.
//
// Complexity: O((V + E) log E) time, O(V + E) space.
func Dijkstra(n int, edges [][]int, directed bool, source int) ([]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, directed)
	if err != nil {
		return nil, err
	}
	if err := graphutil.CheckVertex(n, source); err != nil {
		return nil, err
	}
	for u, out := range adj {
		for _, e := range out {
			if e.Weight < 0 {
				return nil, fmt.Errorf("%w: %d->%d has weight %d", ErrNegativeWeight, u, e.To, e.Weight)
			}
		}
	}
	dist := make([]int, n)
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
		for _, e := range adj[item.vertex] {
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
