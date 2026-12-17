// Directed or undirected graph stored as an n by n boolean matrix, with
// constant-time edge operations, neighbours, degrees and edge listing.
//
// Author: Animesh Kumar Dubey

package graph

// AdjacencyMatrix stores the graph as an n x n table: has[u][v] is true when
// the edge u -> v exists. An undirected graph keeps the table symmetric.
//
// Invariants: has[u][u] is always false (no self-loops); undirected implies
// has[u][v] == has[v][u]; edges equals the number of stored edges
// (undirected ones once).
type AdjacencyMatrix struct {
	has      [][]bool
	directed bool
	edges    int
}

// NewAdjacencyMatrix returns a graph with vertices 0..n-1 and no edges, or
// ErrNegativeVertexCount.
//
// Complexity: O(n^2) time and space, even with no edges.
func NewAdjacencyMatrix(n int, directed bool) (*AdjacencyMatrix, error) {
	if err := checkCount(n); err != nil {
		return nil, err
	}
	has := make([][]bool, n)
	for i := range has {
		has[i] = make([]bool, n)
	}
	return &AdjacencyMatrix{has: has, directed: directed}, nil
}

// AddEdge adds the edge u -> v (both directions if undirected) and reports
// whether it was new. ErrVertexOutOfRange or ErrSelfLoop otherwise.
//
// Complexity: O(1).
func (g *AdjacencyMatrix) AddEdge(u, v int) (bool, error) {
	if err := checkVertices(len(g.has), u, v); err != nil {
		return false, err
	}
	if u == v {
		return false, selfLoop(u)
	}
	if g.has[u][v] {
		return false, nil
	}
	g.has[u][v] = true
	if !g.directed {
		g.has[v][u] = true
	}
	g.edges++
	return true, nil
}

// RemoveEdge removes u -> v (both directions if undirected) and reports
// whether it existed.
//
// Complexity: O(1).
func (g *AdjacencyMatrix) RemoveEdge(u, v int) (bool, error) {
	if err := checkVertices(len(g.has), u, v); err != nil {
		return false, err
	}
	if !g.has[u][v] {
		return false, nil
	}
	g.has[u][v] = false
	if !g.directed {
		g.has[v][u] = false
	}
	g.edges--
	return true, nil
}

// HasEdge reports whether u -> v exists.
//
// Complexity: O(1), the matrix's strength.
func (g *AdjacencyMatrix) HasEdge(u, v int) (bool, error) {
	if err := checkVertices(len(g.has), u, v); err != nil {
		return false, err
	}
	return g.has[u][v], nil
}

// Neighbors returns u's neighbours in ascending order by scanning row u
// (never nil).
//
// Complexity: O(n), whatever the degree: the matrix's weakness.
func (g *AdjacencyMatrix) Neighbors(u int) ([]int, error) {
	if err := checkVertices(len(g.has), u); err != nil {
		return nil, err
	}
	out := []int{}
	for v, ok := range g.has[u] {
		if ok {
			out = append(out, v)
		}
	}
	return out, nil
}

// Degree counts the true entries of row u.
//
// Complexity: O(n).
func (g *AdjacencyMatrix) Degree(u int) (int, error) {
	neighbors, err := g.Neighbors(u)
	return len(neighbors), err
}

// InDegree counts the true entries of column u.
//
// Complexity: O(n).
func (g *AdjacencyMatrix) InDegree(u int) (int, error) {
	if err := checkVertices(len(g.has), u); err != nil {
		return 0, err
	}
	count := 0
	for _, row := range g.has {
		if row[u] {
			count++
		}
	}
	return count, nil
}

// Edges returns every edge sorted lexicographically; an undirected edge is
// listed once, with u < v.
//
// Complexity: O(n^2).
func (g *AdjacencyMatrix) Edges() [][2]int { return edgesOf(g) }

// VertexCount returns n.
//
// Complexity: O(1).
func (g *AdjacencyMatrix) VertexCount() int { return len(g.has) }

// EdgeCount returns the number of edges.
//
// Complexity: O(1).
func (g *AdjacencyMatrix) EdgeCount() int { return g.edges }

// Directed reports whether the graph is directed.
//
// Complexity: O(1).
func (g *AdjacencyMatrix) Directed() bool { return g.directed }
