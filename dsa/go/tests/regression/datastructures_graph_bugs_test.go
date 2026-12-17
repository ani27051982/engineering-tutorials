//go:build regression

// Regression tests: datastructures graph bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/datastructures/graph"
)

// Named bug regressions for the graph data structure, run against both
// representations.

// DSBothGraphs returns a fresh adjacency list and matrix with n vertices.
func DSBothGraphs(t *testing.T, n int, directed bool) map[string]graph.Graph {
	t.Helper()
	l, err := graph.NewAdjacencyList(n, directed)
	if err != nil {
		t.Fatal(err)
	}
	m, err := graph.NewAdjacencyMatrix(n, directed)
	if err != nil {
		t.Fatal(err)
	}
	return map[string]graph.Graph{"list": l, "matrix": m}
}

// Bug (undirected_remove_edge_removes_both_directions): RemoveEdge(0, 1)
// deleted 1 from 0's neighbours but left 0 among 1's.
func TestDSGraphUndirectedRemoveEdgeRemovesBothDirections(t *testing.T) {
	for name, g := range DSBothGraphs(t, 3, false) {
		g.AddEdge(0, 1)
		g.AddEdge(1, 2)
		if ok, _ := g.RemoveEdge(1, 0); !ok {
			t.Fatalf("%s: RemoveEdge(1, 0) = false", name)
		}
		has, _ := g.HasEdge(0, 1)
		n1, _ := g.Neighbors(1)
		if has || !slices.Equal(n1, []int{2}) || g.EdgeCount() != 1 {
			t.Fatalf("%s: HasEdge(0,1)=%v Neighbors(1)=%v EdgeCount=%d", name, has, n1, g.EdgeCount())
		}
	}
}

// Bug (graph_rejects_parallel_edges_and_self_loops): the list accepted a
// second copy of an edge (or a loop) that the matrix cannot represent.
func TestDSGraphRejectsParallelEdgesAndSelfLoops(t *testing.T) {
	for _, directed := range []bool{false, true} {
		for name, g := range DSBothGraphs(t, 3, directed) {
			g.AddEdge(0, 2)
			if ok, err := g.AddEdge(0, 2); ok || err != nil {
				t.Fatalf("%s directed=%v: repeated AddEdge = %v, %v", name, directed, ok, err)
			}
			if ok, err := g.AddEdge(1, 1); ok || !errors.Is(err, graph.ErrSelfLoop) {
				t.Fatalf("%s directed=%v: AddEdge(1, 1) = %v, %v", name, directed, ok, err)
			}
			if d, _ := g.Degree(0); d != 1 || g.EdgeCount() != 1 {
				t.Fatalf("%s directed=%v: Degree(0)=%d EdgeCount=%d", name, directed, d, g.EdgeCount())
			}
		}
	}
}

// Bug (undirected_edges_listed_once): Edges listed every undirected edge in
// both directions.
func TestDSGraphUndirectedEdgesListedOnce(t *testing.T) {
	for name, g := range DSBothGraphs(t, 4, false) {
		g.AddEdge(3, 0)
		g.AddEdge(2, 1)
		g.AddEdge(0, 1)
		if got, want := g.Edges(), [][2]int{{0, 1}, {0, 3}, {1, 2}}; !slices.Equal(got, want) {
			t.Fatalf("%s: Edges = %v, want %v", name, got, want)
		}
	}
}
