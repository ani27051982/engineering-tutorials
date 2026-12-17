// Package cycledetection decides whether a graph contains a cycle, for
// directed and undirected multigraphs (self-loops and parallel edges allowed).
//
// Author: Animesh Kumar Dubey
package cycledetection

import "tutorials/dsa/algorithms/graphutil"

// Vertex colours for the directed search.
const (
	white = iota // not visited yet
	grey         // on the current DFS path (recursion stack)
	black        // finished: every vertex reachable from it was explored
)

// HasCycle reports whether the graph with vertices 0..n-1 and the given
// edges ([u, v] or [u, v, w]; weights are ignored) contains a cycle.
//
// Directed: three-colour DFS started from every white vertex 0..n-1 (a cycle
// need not be reachable from vertex 0). An edge to a GREY vertex goes back to
// a vertex on the current path, so it closes a cycle; a self-loop is such an
// edge. An edge to a BLACK vertex is not a cycle: that vertex was finished
// earlier and cannot reach the current path, or it would still be grey (in
// the diamond 0->1->3, 0->2->3 the second visit of 3 is harmless). A plain
// visited flag cannot tell grey from black and reports false cycles.
//
// Undirected: a self-loop is a cycle, and so are two parallel edges u-v (a
// cycle of length 2 in a multigraph). DFS walks every edge except the ONE
// edge it arrived by, identified by its index; reaching an already seen
// vertex any other way closes a cycle. Skipping every edge back to the parent
// VERTEX instead would miss the parallel-edge cycle; skipping nothing would
// call every single edge a cycle.
//
// Errors: the shared validation from graphutil (n < 0, malformed edge,
// endpoint outside [0, n)).
//
// Complexity: O(V + E) time and O(V + E) space (adjacency lists plus the
// recursion stack).
func HasCycle(n int, edges [][]int, directed bool) (bool, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, directed)
	if err != nil {
		return false, err
	}
	if directed {
		return hasDirectedCycle(adj), nil
	}
	return hasUndirectedCycle(n, edges), nil
}

// hasDirectedCycle runs the three-colour DFS from every unvisited vertex.
func hasDirectedCycle(adj [][]graphutil.Edge) bool {
	colour := make([]int, len(adj))
	var visit func(u int) bool
	visit = func(u int) bool {
		colour[u] = grey
		for _, e := range adj[u] {
			if colour[e.To] == grey || (colour[e.To] == white && visit(e.To)) {
				return true
			}
		}
		colour[u] = black
		return false
	}
	for s := range adj {
		if colour[s] == white && visit(s) {
			return true
		}
	}
	return false
}

// incidence is one end of an undirected edge: the neighbour and the index of
// the edge in the input list.
type incidence struct {
	to, edge int
}

// hasUndirectedCycle runs a DFS that skips only the edge it arrived by.
// The edges have already been validated.
func hasUndirectedCycle(n int, edges [][]int) bool {
	inc := make([][]incidence, n)
	for i, e := range edges {
		inc[e[0]] = append(inc[e[0]], incidence{e[1], i})
		inc[e[1]] = append(inc[e[1]], incidence{e[0], i}) // a self-loop appears twice
	}
	seen := make([]bool, n)
	var visit func(u, via int) bool
	visit = func(u, via int) bool {
		seen[u] = true
		for _, x := range inc[u] {
			if x.edge == via {
				continue // the edge we came in by is not a way back
			}
			if seen[x.to] || visit(x.to, x.edge) {
				return true
			}
		}
		return false
	}
	for s := 0; s < n; s++ {
		if !seen[s] && visit(s, -1) {
			return true
		}
	}
	return false
}
