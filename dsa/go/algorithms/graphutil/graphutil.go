// Package graphutil is support code shared by the graph algorithm lessons
// (graphtraversal, shortestpath, graphordering, minimumspanningtree). It is
// not a lesson itself.
//
// Every graph algorithm in this repo takes plain inputs instead of a Graph
// object:
//
//   - n: the number of vertices, which are the integers 0..n-1;
//   - edges: a list of [u, v] (weight 1) or [u, v, w] triples;
//   - directed: whether an edge [u, v] also lets you go from v to u.
//
// BuildAdjacency turns those inputs into adjacency lists. The lists keep the
// edges in input order, and an undirected edge is appended to BOTH endpoints'
// lists at the moment it is read. That is what makes traversal orders
// deterministic, so all six languages produce the same visit order for the
// shared fixtures.
//
// The data structure lesson about graphs themselves (adjacency list vs
// adjacency matrix) lives in datastructures/graph.
//
// Author: Animesh Kumar Dubey
package graphutil

import (
	"errors"
	"fmt"
)

// Sentinel errors. They are wrapped with details; test with errors.Is.
var (
	// ErrInvalidSize is returned for a negative vertex count.
	ErrInvalidSize = errors.New("vertex count must be >= 0")
	// ErrVertexOutOfRange is returned when a vertex id is not in [0, n).
	ErrVertexOutOfRange = errors.New("vertex out of range")
	// ErrMalformedEdge is returned for an edge that is not [u, v] or [u, v, w].
	ErrMalformedEdge = errors.New("edge must be [u, v] or [u, v, w]")
)

// DefaultWeight is the weight of an edge given as [u, v].
const DefaultWeight = 1

// Edge is one entry of an adjacency list: an edge to vertex To with Weight.
type Edge struct {
	To     int
	Weight int
}

// CheckVertex returns ErrVertexOutOfRange (wrapped) unless 0 <= v < n.
// Algorithms use it to validate their source vertex.
//
// Complexity: O(1).
func CheckVertex(n, v int) error {
	if v < 0 || v >= n {
		return fmt.Errorf("%w: %d not in [0, %d)", ErrVertexOutOfRange, v, n)
	}
	return nil
}

// BuildAdjacency returns adjacency lists for a graph with n vertices.
// adj[u] lists the edges leaving u in input order. When directed is false,
// the edge [u, v, w] is stored as u->v AND v->u. Parallel edges and
// self-loops are kept as given (an undirected self-loop appears twice in its
// vertex's list, once for each "end").
//
// Errors: ErrInvalidSize for n < 0, ErrMalformedEdge for an edge with other
// than 2 or 3 numbers, ErrVertexOutOfRange for an endpoint outside [0, n).
//
// Complexity: O(n + len(edges)) time and space.
func BuildAdjacency(n int, edges [][]int, directed bool) ([][]Edge, error) {
	if n < 0 {
		return nil, fmt.Errorf("%w: got %d", ErrInvalidSize, n)
	}
	adj := make([][]Edge, n)
	for i, e := range edges {
		if len(e) != 2 && len(e) != 3 {
			return nil, fmt.Errorf("%w: edge %d is %v", ErrMalformedEdge, i, e)
		}
		u, v, w := e[0], e[1], DefaultWeight
		if len(e) == 3 {
			w = e[2]
		}
		if err := CheckVertex(n, u); err != nil {
			return nil, fmt.Errorf("edge %d: %w", i, err)
		}
		if err := CheckVertex(n, v); err != nil {
			return nil, fmt.Errorf("edge %d: %w", i, err)
		}
		adj[u] = append(adj[u], Edge{To: v, Weight: w})
		if !directed {
			adj[v] = append(adj[v], Edge{To: u, Weight: w})
		}
	}
	return adj, nil
}
