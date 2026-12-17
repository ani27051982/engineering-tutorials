// Package dfs implements recursive depth-first search on a graph given as
// plain inputs (n, edges, directed, source); see algorithms/graphutil.
//
// Author: Animesh Kumar Dubey
package dfs

import "tutorials/dsa/algorithms/graphutil"

// DFS returns the vertices reachable from source in recursive depth-first
// pre-order, visiting neighbours in adjacency-list (edge input) order.
//
// The recursion depth can reach V on a long path. Go grows goroutine stacks
// on demand, so this is fine for tutorial-sized graphs; for huge graphs an
// explicit stack avoids the deep recursion (it must push neighbours in
// reverse to give the same order).
//
// Errors: those of graphutil.BuildAdjacency, and
// graphutil.ErrVertexOutOfRange for a bad source.
//
// Complexity: O(V + E) time, O(V + E) space.
func DFS(n int, edges [][]int, directed bool, source int) ([]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, directed)
	if err != nil {
		return nil, err
	}
	if err := graphutil.CheckVertex(n, source); err != nil {
		return nil, err
	}
	seen := make([]bool, n)
	order := []int{}
	var visit func(u int)
	visit = func(u int) {
		seen[u] = true
		order = append(order, u) // pre-order: record before the children
		for _, e := range adj[u] {
			if !seen[e.To] {
				visit(e.To)
			}
		}
	}
	visit(source)
	return order, nil
}
