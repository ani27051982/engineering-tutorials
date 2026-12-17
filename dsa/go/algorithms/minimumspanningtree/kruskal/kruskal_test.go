// Unit tests for kruskal.go in the kruskal package.
//
// Author: Animesh Kumar Dubey

package kruskal

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestKruskal(t *testing.T) {
	tests := []struct {
		name  string
		n     int
		edges [][]int
		want  [][]int
	}{
		{"empty graph", 0, nil, [][]int{}},
		{"single vertex", 1, nil, [][]int{}},
		{"classic", 5, [][]int{{0, 1, 2}, {0, 3, 6}, {1, 2, 3}, {1, 3, 8}, {1, 4, 5}, {2, 4, 7}, {3, 4, 9}},
			[][]int{{0, 1, 2}, {1, 2, 3}, {1, 4, 5}, {0, 3, 6}}},
		{"ties keep input order", 4, [][]int{{2, 3, 1}, {0, 1, 1}, {1, 2, 2}, {0, 2, 2}},
			[][]int{{2, 3, 1}, {0, 1, 1}, {1, 2, 2}}},
		{"forest", 5, [][]int{{0, 1, 3}, {3, 4, 1}}, [][]int{{3, 4, 1}, {0, 1, 3}}},
		{"self-loop never chosen", 2, [][]int{{0, 0, -5}, {0, 1, 2}}, [][]int{{0, 1, 2}}},
		{"orientation kept, weight filled in", 2, [][]int{{1, 0}}, [][]int{{1, 0, 1}}},
		{"negative weights", 3, [][]int{{0, 1, -3}, {1, 2, -1}, {0, 2, 4}}, [][]int{{0, 1, -3}, {1, 2, -1}}},
	}
	for _, tc := range tests {
		got, err := Kruskal(tc.n, tc.edges)
		if err != nil || !reflect.DeepEqual(got, tc.want) {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestKruskalDoesNotMutateInput(t *testing.T) {
	edges := [][]int{{1, 0}, {0, 2, 5}}
	_, _ = Kruskal(3, edges)
	if !reflect.DeepEqual(edges, [][]int{{1, 0}, {0, 2, 5}}) {
		t.Fatalf("input mutated: %v", edges)
	}
}

func TestKruskalValidatesInput(t *testing.T) {
	if _, err := Kruskal(2, [][]int{{0, 2, 1}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := Kruskal(-1, nil); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("negative n: %v", err)
	}
}

func TestDisjointSet(t *testing.T) {
	ds := newDisjointSet(6)
	if !ds.union(0, 1) || !ds.union(2, 3) || !ds.union(1, 3) {
		t.Fatal("unions of different sets must succeed")
	}
	if ds.union(0, 2) {
		t.Fatal("0 and 2 are already connected")
	}
	if ds.find(0) != ds.find(3) || ds.find(4) == ds.find(0) {
		t.Fatal("wrong sets")
	}
	// Union by rank: merging two rank-1 trees gives rank 2 at the root.
	if r := ds.rank[ds.find(0)]; r != 2 {
		t.Fatalf("root rank = %d, want 2", r)
	}
}
