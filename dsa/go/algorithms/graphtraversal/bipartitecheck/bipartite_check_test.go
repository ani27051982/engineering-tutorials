// Unit tests for bipartite_check.go in the bipartitecheck package.
//
// Author: Animesh Kumar Dubey

package bipartitecheck

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestBipartite(t *testing.T) {
	tests := []struct {
		name     string
		n        int
		edges    [][]int
		want     bool
		coloring []int
	}{
		{"empty graph", 0, nil, true, []int{}},
		{"single vertex", 1, nil, true, []int{0}},
		{"even cycle", 4, [][]int{{0, 1}, {1, 2}, {2, 3}, {3, 0}}, true, []int{0, 1, 0, 1}},
		{"odd cycle", 3, [][]int{{0, 1}, {1, 2}, {2, 0}}, false, []int{}},
		{"self-loop", 2, [][]int{{0, 1}, {1, 1}}, false, []int{}},
		{"parallel edges", 2, [][]int{{0, 1}, {1, 0}}, true, []int{0, 1}},
		{"smallest vertex reached last", 4, [][]int{{3, 2}, {2, 1}, {1, 0}}, true, []int{0, 1, 0, 1}},
		{"each component starts at 0", 5, [][]int{{1, 2}, {4, 3}}, true, []int{0, 0, 1, 0, 1}},
		{"odd cycle in second component", 6, [][]int{{0, 1}, {2, 3}, {3, 4}, {4, 2}}, false, []int{}},
	}
	for _, tc := range tests {
		ok, err := IsBipartite(tc.n, tc.edges)
		if err != nil || ok != tc.want {
			t.Errorf("%s: IsBipartite = (%v, %v), want %v", tc.name, ok, err, tc.want)
		}
		colour, err := BipartiteColoring(tc.n, tc.edges)
		if err != nil || !slices.Equal(colour, tc.coloring) || colour == nil {
			t.Errorf("%s: BipartiteColoring = (%v, %v), want %v", tc.name, colour, err, tc.coloring)
		}
	}
}

func TestColoringIsProper(t *testing.T) {
	edges := [][]int{{0, 3}, {0, 4}, {1, 4}, {2, 5}, {1, 5}, {6, 7}}
	colour, _ := BipartiteColoring(8, edges)
	for _, e := range edges {
		if colour[e[0]] == colour[e[1]] {
			t.Fatalf("edge %v joins equal colours in %v", e, colour)
		}
	}
}

func TestBipartiteValidatesInput(t *testing.T) {
	if _, err := IsBipartite(2, [][]int{{0, 2}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("IsBipartite: %v", err)
	}
	if _, err := BipartiteColoring(2, [][]int{{-1, 0}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("BipartiteColoring: %v", err)
	}
}
