// Unit tests for graph.go in the graph package.
//
// Author: Animesh Kumar Dubey

package graph

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// both returns a fresh adjacency list and matrix with n vertices.
func both(t *testing.T, n int, directed bool) map[string]Graph {
	t.Helper()
	l, err := NewAdjacencyList(n, directed)
	if err != nil {
		t.Fatal(err)
	}
	m, err := NewAdjacencyMatrix(n, directed)
	if err != nil {
		t.Fatal(err)
	}
	return map[string]Graph{"list": l, "matrix": m}
}

func TestNegativeVertexCount(t *testing.T) {
	if _, err := NewAdjacencyList(-1, false); !errors.Is(err, ErrNegativeVertexCount) {
		t.Errorf("list: %v", err)
	}
	if _, err := NewAdjacencyMatrix(-1, true); !errors.Is(err, ErrNegativeVertexCount) {
		t.Errorf("matrix: %v", err)
	}
}

func TestOutOfRangeErrors(t *testing.T) {
	for name, g := range both(t, 3, true) {
		if _, err := g.AddEdge(0, 3); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s AddEdge: %v", name, err)
		}
		if _, err := g.RemoveEdge(-1, 0); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s RemoveEdge: %v", name, err)
		}
		if _, err := g.HasEdge(0, 5); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s HasEdge: %v", name, err)
		}
		if _, err := g.Neighbors(3); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s Neighbors: %v", name, err)
		}
		if _, err := g.Degree(-2); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s Degree: %v", name, err)
		}
		if _, err := g.InDegree(9); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("%s InDegree: %v", name, err)
		}
		if _, err := g.AddEdge(2, 2); !errors.Is(err, ErrSelfLoop) {
			t.Errorf("%s self-loop: %v", name, err)
		}
		if g.EdgeCount() != 0 {
			t.Errorf("%s: a failed call added an edge", name)
		}
	}
}

func TestEmptyGraph(t *testing.T) {
	for name, g := range both(t, 0, false) {
		if g.VertexCount() != 0 || g.EdgeCount() != 0 || g.Edges() == nil || len(g.Edges()) != 0 {
			t.Errorf("%s: empty graph state", name)
		}
	}
}

func TestDirectedDegrees(t *testing.T) {
	for name, g := range both(t, 4, true) {
		for _, e := range [][2]int{{0, 1}, {0, 2}, {3, 0}, {2, 0}} {
			g.AddEdge(e[0], e[1])
		}
		out, _ := g.Degree(0)
		in, _ := g.InDegree(0)
		n0, _ := g.Neighbors(0)
		if out != 2 || in != 2 || !slices.Equal(n0, []int{1, 2}) || !g.Directed() {
			t.Errorf("%s: out %d in %d neighbors %v", name, out, in, n0)
		}
		if has, _ := g.HasEdge(1, 0); has {
			t.Errorf("%s: directed edge reported backwards", name)
		}
		if got := g.Edges(); !slices.Equal(got, [][2]int{{0, 1}, {0, 2}, {2, 0}, {3, 0}}) {
			t.Errorf("%s: Edges = %v", name, got)
		}
	}
}

// TestRepresentationsAgree applies the same seeded random operations to
// both representations and compares every answer.
func TestRepresentationsAgree(t *testing.T) {
	for _, directed := range []bool{false, true} {
		rng := rand.New(rand.NewSource(12))
		l, _ := NewAdjacencyList(8, directed)
		m, _ := NewAdjacencyMatrix(8, directed)
		for step := 0; step < 2000; step++ {
			u, v := rng.Intn(9)-1, rng.Intn(9)-1 // -1 is out of range on purpose
			var a1, a2 bool
			var e1, e2 error
			if rng.Intn(3) == 0 {
				a1, e1 = l.RemoveEdge(u, v)
				a2, e2 = m.RemoveEdge(u, v)
			} else {
				a1, e1 = l.AddEdge(u, v)
				a2, e2 = m.AddEdge(u, v)
			}
			if a1 != a2 || (e1 == nil) != (e2 == nil) {
				t.Fatalf("directed=%v step %d (%d,%d): list %v %v, matrix %v %v", directed, step, u, v, a1, e1, a2, e2)
			}
			for x := 0; x < 8; x++ {
				n1, _ := l.Neighbors(x)
				n2, _ := m.Neighbors(x)
				d1, _ := l.InDegree(x)
				d2, _ := m.InDegree(x)
				if !slices.Equal(n1, n2) || d1 != d2 {
					t.Fatalf("vertex %d: list %v/%d, matrix %v/%d", x, n1, d1, n2, d2)
				}
			}
			if !slices.Equal(l.Edges(), m.Edges()) || l.EdgeCount() != m.EdgeCount() || len(l.Edges()) != l.EdgeCount() {
				t.Fatalf("edges differ: %v vs %v", l.Edges(), m.Edges())
			}
		}
	}
}
