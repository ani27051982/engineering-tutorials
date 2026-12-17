// Package bipartitecheck decides whether an undirected graph is bipartite
// (2-colourable) and returns a canonical 2-colouring when it is.
//
// Author: Animesh Kumar Dubey
package bipartitecheck

import "tutorials/dsa/algorithms/graphutil"

// IsBipartite reports whether the vertices can be split into two sides with
// every edge going between the sides, i.e. whether the graph has no
// odd-length cycle. Edges are treated as undirected; a self-loop makes the
// graph non-bipartite. The empty graph (n = 0) is bipartite.
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(V + E) time and space.
func IsBipartite(n int, edges [][]int) (bool, error) {
	colour, err := BipartiteColoring(n, edges)
	if err != nil {
		return false, err
	}
	return n == 0 || len(colour) > 0, nil
}

// BipartiteColoring returns colour[v] in {0, 1} for every vertex such that
// every edge joins different colours, or an empty slice when no such
// colouring exists. Note that n = 0 also returns an empty slice, so use
// IsBipartite to tell the two cases apart.
//
// It runs a BFS from every uncoloured vertex in ascending order, giving the
// start colour 0 and each newly reached neighbour the opposite colour of the
// vertex it was reached from. An edge between two vertices of the SAME colour
// closes an odd cycle (or is a self-loop), so the graph is not bipartite.
//
// The answer is canonical: within a connected bipartite component there are
// exactly two valid colourings (swap the colours), and starting each
// component at its smallest vertex with colour 0 picks one of them, whatever
// the traversal order.
//
// Errors: the shared validation from graphutil.
//
// Complexity: O(V + E) time and space.
func BipartiteColoring(n int, edges [][]int) ([]int, error) {
	adj, err := graphutil.BuildAdjacency(n, edges, false)
	if err != nil {
		return nil, err
	}
	colour := make([]int, n)
	for i := range colour {
		colour[i] = -1 // uncoloured
	}
	queue := make([]int, 0, n)
	for s := 0; s < n; s++ {
		if colour[s] != -1 {
			continue
		}
		colour[s] = 0 // smallest vertex of its component: canonical choice
		queue = append(queue[:0], s)
		for head := 0; head < len(queue); head++ {
			u := queue[head]
			for _, e := range adj[u] {
				switch {
				case colour[e.To] == -1:
					colour[e.To] = 1 - colour[u]
					queue = append(queue, e.To)
				case colour[e.To] == colour[u]:
					return []int{}, nil // odd cycle or self-loop
				}
			}
		}
	}
	return colour, nil
}
