// Package topologicalsortdfs implements topological sorting by depth-first
// search (reverse post-order).
//
// Author: Animesh Kumar Dubey
package topologicalsortdfs

import "tutorials/dsa/algorithms/graphutil"

// Vertex colours of the DFS.
const (
	white = iota // not visited yet
	grey         // on the current DFS path
	black        // finished
)

// TopologicalSort returns an order of the vertices 0..n-1 in which every
// directed edge [u, v] has u before v, or an empty slice when the graph has a
// cycle (a self-loop counts). Weights are ignored. n = 0 also gives [].
//
// It runs a DFS from every white vertex in ascending order, visiting
// neighbours in edge order, and appends a vertex to post when it FINISHES
// (after everything reachable from it). Every edge u -> v of a DAG has v
// finishing before u, so post reversed is a topological order. An edge to a
// GREY vertex points back into the current path: a cycle, so no order exists.
// (A plain visited flag cannot tell that back edge from a harmless edge to an
// already finished vertex.)
//
// Example: with no edges and n = 3 the DFS finishes 0, 1, 2 and the answer is
// [2 1 0], a different (equally valid) order than Kahn's [0 1 2].
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(V + E) time and space.
func TopologicalSort(n int, edges [][]int) ([]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, true)
	if err != nil {
		return nil, err
	}
	colour := make([]int, n)
	post := make([]int, 0, n)
	// visit reports false as soon as it finds a cycle.
	var visit func(u int) bool
	visit = func(u int) bool {
		colour[u] = grey
		for _, e := range adj[u] {
			if colour[e.To] == grey || (colour[e.To] == white && !visit(e.To)) {
				return false
			}
		}
		colour[u] = black
		post = append(post, u)
		return true
	}
	for s := 0; s < n; s++ {
		if colour[s] == white && !visit(s) {
			return []int{}, nil
		}
	}
	for i, j := 0, len(post)-1; i < j; i, j = i+1, j-1 {
		post[i], post[j] = post[j], post[i]
	}
	return post, nil
}
