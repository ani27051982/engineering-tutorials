// Unit tests for graphutil.go in the graphutil package.
//
// Author: Animesh Kumar Dubey

package graphutil

import (
	"errors"
	"slices"
	"testing"
)

func TestBuildAdjacencyRejectsNegativeSize(t *testing.T) {
	if _, err := BuildAdjacency(-1, nil, true); !errors.Is(err, ErrInvalidSize) {
		t.Fatalf("error = %v", err)
	}
	adj, err := BuildAdjacency(0, nil, false)
	if err != nil || len(adj) != 0 {
		t.Fatal("an empty graph should be allowed")
	}
}

func TestBuildAdjacencyValidatesEdges(t *testing.T) {
	for _, e := range [][]int{{-1, 0}, {0, 2}, {5, 5, 1}} {
		if _, err := BuildAdjacency(2, [][]int{e}, true); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("edge %v: error = %v", e, err)
		}
	}
	for _, e := range [][]int{{}, {0}, {0, 1, 2, 3}} {
		if _, err := BuildAdjacency(2, [][]int{e}, true); !errors.Is(err, ErrMalformedEdge) {
			t.Errorf("edge %v: error = %v", e, err)
		}
	}
}

func TestUndirectedEdgeAppendsToBothLists(t *testing.T) {
	adj, err := BuildAdjacency(3, [][]int{{0, 1, 5}, {2, 0}}, false)
	if err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(adj[0], []Edge{{1, 5}, {2, DefaultWeight}}) || !slices.Equal(adj[1], []Edge{{0, 5}}) ||
		!slices.Equal(adj[2], []Edge{{0, DefaultWeight}}) {
		t.Fatalf("adjacency = %v", adj)
	}
}

func TestDirectedEdgeAppendsToSourceOnly(t *testing.T) {
	adj, _ := BuildAdjacency(2, [][]int{{0, 1}, {0, 1, 7}}, true)
	if !slices.Equal(adj[0], []Edge{{1, 1}, {1, 7}}) || len(adj[1]) != 0 {
		t.Fatalf("adjacency = %v (parallel edges must be kept in order)", adj)
	}
}

func TestCheckVertex(t *testing.T) {
	if CheckVertex(3, 0) != nil || CheckVertex(3, 2) != nil {
		t.Fatal("valid vertices rejected")
	}
	for _, v := range []int{-1, 3} {
		if err := CheckVertex(3, v); !errors.Is(err, ErrVertexOutOfRange) {
			t.Errorf("CheckVertex(3, %d) = %v", v, err)
		}
	}
}
