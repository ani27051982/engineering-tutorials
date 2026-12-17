// Package bfs implements breadth-first search on a graph given as plain
// inputs (n, edges, directed, source); see algorithms/graphutil.
//
// Author: Animesh Kumar Dubey
package bfs

import (
	"tutorials/dsa/algorithms/graphutil"
	"tutorials/dsa/datastructures/queue"
)

// BFS returns the vertices reachable from source in breadth-first order: the
// source, then every vertex at distance 1, then distance 2, and so on.
// Neighbours are visited in adjacency-list (edge input) order.
//
// It uses the tutorial circular-buffer queue from datastructures/queue.
// A vertex is marked as seen when it is ENQUEUED, not when it is dequeued;
// marking late lets the same vertex enter the queue several times.
//
// Errors: those of graphutil.BuildAdjacency, and
// graphutil.ErrVertexOutOfRange for a bad source.
//
// Complexity: O(V + E) time, O(V + E) space (the adjacency lists).
func BFS(n int, edges [][]int, directed bool, source int) ([]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, directed)
	if err != nil {
		return nil, err
	}
	if err := graphutil.CheckVertex(n, source); err != nil {
		return nil, err
	}
	seen := make([]bool, n)
	order := []int{}
	q := queue.New[int]()
	seen[source] = true
	q.Enqueue(source)
	for !q.IsEmpty() {
		u, _ := q.Dequeue() // cannot fail: the queue is not empty
		order = append(order, u)
		for _, e := range adj[u] {
			if !seen[e.To] {
				seen[e.To] = true
				q.Enqueue(e.To)
			}
		}
	}
	return order, nil
}
