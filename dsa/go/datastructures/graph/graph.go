// Package graph implements a simple, unweighted graph on vertices 0..n-1 in
// two representations behind ONE interface:
//
//   - AdjacencyList (adjacency_list.go): one neighbour slice per vertex;
//     space O(V + E), best for sparse graphs.
//   - AdjacencyMatrix (adjacency_matrix.go): an n x n table of booleans;
//     space O(V^2), O(1) edge tests, best for dense graphs.
//
// "Simple" means no self-loops and no parallel edges (the matrix could not
// represent them, so both types refuse them). An undirected edge is stored
// in both directions but counted once.
//
// Note: the graph ALGORITHMS in algorithms/ take plain (n, edges) inputs and
// keep edge insertion order (algorithms/graphutil). This data structure
// instead reports neighbours in ascending order, so both representations
// give identical answers.
//
// Author: Animesh Kumar Dubey
package graph

import (
	"errors"
	"fmt"
)

// Errors returned by the constructors and methods. Wrapped with details, so
// compare with errors.Is.
var (
	ErrNegativeVertexCount = errors.New("vertex count must be >= 0")
	ErrVertexOutOfRange    = errors.New("vertex out of range")
	ErrSelfLoop            = errors.New("self-loops are not allowed")
)

// Graph is the interface both representations implement.
type Graph interface {
	// AddEdge adds u -> v (and v -> u if undirected) and reports whether it
	// was new. Errors: ErrVertexOutOfRange, ErrSelfLoop.
	AddEdge(u, v int) (bool, error)
	// RemoveEdge removes the edge and reports whether it existed.
	RemoveEdge(u, v int) (bool, error)
	// HasEdge reports whether u -> v exists.
	HasEdge(u, v int) (bool, error)
	// Neighbors returns u's (out-)neighbours in ascending order.
	Neighbors(u int) ([]int, error)
	// Degree returns u's neighbour count (out-degree if directed).
	Degree(u int) (int, error)
	// InDegree returns the number of edges into u (= Degree if undirected).
	InDegree(u int) (int, error)
	// Edges returns every edge as [u, v], sorted; an undirected edge is
	// listed once, with u < v.
	Edges() [][2]int
	// VertexCount returns n.
	VertexCount() int
	// EdgeCount returns the number of edges (undirected edges count once).
	EdgeCount() int
	// Directed reports whether the graph is directed.
	Directed() bool
}

// checkVertices returns ErrVertexOutOfRange unless every v is in [0, n).
func checkVertices(n int, vs ...int) error {
	for _, v := range vs {
		if v < 0 || v >= n {
			return fmt.Errorf("%w: %d, valid range [0, %d)", ErrVertexOutOfRange, v, n)
		}
	}
	return nil
}

// checkCount returns ErrNegativeVertexCount for n < 0.
func checkCount(n int) error {
	if n < 0 {
		return fmt.Errorf("%w: got %d", ErrNegativeVertexCount, n)
	}
	return nil
}

// selfLoop builds the error for u == v.
func selfLoop(u int) error { return fmt.Errorf("%w: %d -> %d", ErrSelfLoop, u, u) }

// edgesOf lists the edges of g in lexicographic order from its sorted
// neighbour lists; an undirected edge appears once, as [min, max].
func edgesOf(g Graph) [][2]int {
	out := [][2]int{}
	for u := 0; u < g.VertexCount(); u++ {
		neighbors, _ := g.Neighbors(u) // u is in range
		for _, v := range neighbors {
			if g.Directed() || u < v {
				out = append(out, [2]int{u, v})
			}
		}
	}
	return out
}

// Compile-time checks that both types implement Graph.
var (
	_ Graph = (*AdjacencyList)(nil)
	_ Graph = (*AdjacencyMatrix)(nil)
)
