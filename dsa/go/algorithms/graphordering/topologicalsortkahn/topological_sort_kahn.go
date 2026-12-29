// Package topologicalsortkahn implements Kahn's algorithm for topological
// sorting of a directed graph given as plain inputs (n, edges); see
// algorithms/graphutil.
//
// Author: Animesh Kumar Dubey
package topologicalsortkahn

import (
	"tutorials/dsa/algorithms/graphutil"
	"tutorials/dsa/datastructures/queue"
)

// TopologicalSort returns an ordering of the vertices 0..n-1 in which every
// edge [u, v] has u before v, using Kahn's algorithm. Edges are always
// directed (a topological order is only defined for directed graphs), and an
// optional weight in [u, v, w] is ignored. If the graph has a cycle no such
// order exists and the result is an empty slice.
//
// Determinism: the FIFO queue (the tutorial circular buffer) is seeded with
// the zero in-degree vertices in ascending id, and vertices are released in
// adjacency (edge input) order. Any valid order would do for a build system,
// but the shared fixtures expect exactly this one.
//
// Errors: those of graphutil.BuildAdjacency.
//
// Complexity: O(V + E) time, O(V + E) space.
func TopologicalSort(n int, edges [][]int) ([]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, true)
	if err != nil {
		return nil, err
	}
	indegree := make([]int, n)
	for _, out := range adj {
		for _, e := range out {
			indegree[e.To]++
		}
	}
	q := queue.New[int]()
	for v, d := range indegree {
		if d == 0 {
			q.Enqueue(v)
		}
	}
	order := make([]int, 0, n)
	for !q.IsEmpty() {
		u, _ := q.Dequeue() // cannot fail: the queue is not empty
		order = append(order, u)
		for _, e := range adj[u] {
			indegree[e.To]--
			if indegree[e.To] == 0 {
				q.Enqueue(e.To)
			}
		}
	}
	// Vertices on (or behind) a cycle never reach in-degree 0, so they are missing.
	if len(order) != n {
		return []int{}, nil
	}
	return order, nil
}
