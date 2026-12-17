// Package connectedcomponents splits an undirected graph into its connected
// components.
//
// Author: Animesh Kumar Dubey
package connectedcomponents

import (
	"tutorials/dsa/algorithms/graphutil"
	"tutorials/dsa/algorithms/graphutil/groups"
)

// ConnectedComponents returns the connected components of the graph with
// vertices 0..n-1, treating every edge as undirected (weights are ignored).
// An isolated vertex is a component of its own, so the components partition
// all n vertices.
//
// It runs a BFS from every vertex not yet seen, in ascending order; each BFS
// collects exactly one component, because BFS reaches every vertex connected
// to its start and nothing else. A vertex is marked seen when it is ENQUEUED,
// so no vertex is queued twice even with parallel edges and self-loops.
//
// The result is normalised (see graphutil/groups): each component sorted
// ascending, components ordered by their smallest vertex. n = 0 gives [].
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(V + E) for the searches plus O(V log V) for normalising;
// O(V + E) space.
func ConnectedComponents(n int, edges [][]int) ([][]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, false)
	if err != nil {
		return nil, err
	}
	seen := make([]bool, n)
	var components [][]int
	queue := make([]int, 0, n) // reused; a slice with a read index is a FIFO queue
	for s := 0; s < n; s++ {
		if seen[s] {
			continue
		}
		seen[s] = true
		queue = append(queue[:0], s)
		for head := 0; head < len(queue); head++ {
			for _, e := range adj[queue[head]] {
				if !seen[e.To] {
					seen[e.To] = true
					queue = append(queue, e.To)
				}
			}
		}
		// The queue now holds exactly the vertices of this component.
		components = append(components, append([]int(nil), queue...))
	}
	return groups.Normalise(components), nil
}
