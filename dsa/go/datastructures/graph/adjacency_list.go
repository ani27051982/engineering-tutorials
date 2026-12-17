// Directed or undirected graph stored as per-vertex neighbour slices, with edge
// add, remove and lookup, degrees and edge listing.
//
// Author: Animesh Kumar Dubey

package graph

import "slices"

// AdjacencyList stores, for every vertex, the slice of its (out-)neighbours
// in insertion order. An undirected edge {u, v} appears in both u's and v's
// slice.
//
// Invariants: no slice contains its own vertex or a duplicate; for an
// undirected graph v is in adj[u] exactly when u is in adj[v]; edges equals
// the number of stored edges (undirected ones once).
type AdjacencyList struct {
	adj      [][]int
	directed bool
	edges    int
}

// NewAdjacencyList returns a graph with vertices 0..n-1 and no edges, or
// ErrNegativeVertexCount.
//
// Complexity: O(n).
func NewAdjacencyList(n int, directed bool) (*AdjacencyList, error) {
	if err := checkCount(n); err != nil {
		return nil, err
	}
	return &AdjacencyList{adj: make([][]int, n), directed: directed}, nil
}

// AddEdge adds the edge u -> v (both directions if undirected) and reports
// whether it was new; adding {3, 0} after {0, 3} to an undirected graph
// returns false. ErrVertexOutOfRange or ErrSelfLoop otherwise.
//
// Complexity: O(deg(u)) for the duplicate check.
func (g *AdjacencyList) AddEdge(u, v int) (bool, error) {
	if err := checkVertices(len(g.adj), u, v); err != nil {
		return false, err
	}
	if u == v {
		return false, selfLoop(u)
	}
	if slices.Contains(g.adj[u], v) {
		return false, nil
	}
	g.adj[u] = append(g.adj[u], v)
	if !g.directed {
		g.adj[v] = append(g.adj[v], u)
	}
	g.edges++
	return true, nil
}

// RemoveEdge removes u -> v (both directions if undirected) and reports
// whether it existed. Removing only one direction of an undirected edge
// would leave a half edge that HasEdge(v, u) still reports.
//
// Complexity: O(deg(u) + deg(v)).
func (g *AdjacencyList) RemoveEdge(u, v int) (bool, error) {
	if err := checkVertices(len(g.adj), u, v); err != nil {
		return false, err
	}
	i := slices.Index(g.adj[u], v)
	if i < 0 {
		return false, nil
	}
	g.adj[u] = slices.Delete(g.adj[u], i, i+1)
	if !g.directed {
		g.adj[v] = slices.DeleteFunc(g.adj[v], func(w int) bool { return w == u })
	}
	g.edges--
	return true, nil
}

// HasEdge reports whether u -> v exists.
//
// Complexity: O(deg(u)).
func (g *AdjacencyList) HasEdge(u, v int) (bool, error) {
	if err := checkVertices(len(g.adj), u, v); err != nil {
		return false, err
	}
	return slices.Contains(g.adj[u], v), nil
}

// Neighbors returns a sorted copy of u's neighbour slice (never nil).
//
// Complexity: O(deg(u) log deg(u)).
func (g *AdjacencyList) Neighbors(u int) ([]int, error) {
	if err := checkVertices(len(g.adj), u); err != nil {
		return nil, err
	}
	out := slices.Clone(g.adj[u])
	if out == nil {
		out = []int{}
	}
	slices.Sort(out)
	return out, nil
}

// Degree returns the length of u's neighbour slice: the neighbour count, or
// the out-degree of a directed graph.
//
// Complexity: O(1).
func (g *AdjacencyList) Degree(u int) (int, error) {
	if err := checkVertices(len(g.adj), u); err != nil {
		return 0, err
	}
	return len(g.adj[u]), nil
}

// InDegree returns the number of edges into u. A directed adjacency list
// stores only outgoing edges, so this scans every list.
//
// Complexity: O(V + E).
func (g *AdjacencyList) InDegree(u int) (int, error) {
	if err := checkVertices(len(g.adj), u); err != nil {
		return 0, err
	}
	count := 0
	for _, neighbors := range g.adj {
		if slices.Contains(neighbors, u) {
			count++
		}
	}
	return count, nil
}

// Edges returns every edge sorted lexicographically; an undirected edge is
// listed once, with u < v.
//
// Complexity: O(V + E log E).
func (g *AdjacencyList) Edges() [][2]int { return edgesOf(g) }

// VertexCount returns n.
//
// Complexity: O(1).
func (g *AdjacencyList) VertexCount() int { return len(g.adj) }

// EdgeCount returns the number of edges.
//
// Complexity: O(1).
func (g *AdjacencyList) EdgeCount() int { return g.edges }

// Directed reports whether the graph is directed.
//
// Complexity: O(1).
func (g *AdjacencyList) Directed() bool { return g.directed }
