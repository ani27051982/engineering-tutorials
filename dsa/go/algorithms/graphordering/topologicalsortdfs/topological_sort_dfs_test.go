// Unit tests for topological_sort_dfs.go in the topologicalsortdfs package.
//
// Author: Animesh Kumar Dubey

package topologicalsortdfs

import (
	"errors"
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestTopologicalSort(t *testing.T) {
	tests := []struct {
		name  string
		n     int
		edges [][]int
		want  []int
	}{
		{"empty graph", 0, nil, []int{}},
		{"no edges", 3, nil, []int{2, 1, 0}},
		{"chain", 4, [][]int{{0, 1}, {1, 2}, {2, 3}}, []int{0, 1, 2, 3}},
		{"course schedule", 6, [][]int{{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}}, []int{5, 4, 2, 3, 1, 0}},
		{"diamond", 4, [][]int{{0, 1}, {0, 2}, {1, 3}, {2, 3}}, []int{0, 2, 1, 3}},
		{"parallel edges", 3, [][]int{{0, 1}, {0, 1}, {1, 2}}, []int{0, 1, 2}},
		{"cycle", 3, [][]int{{0, 1}, {1, 2}, {2, 0}}, []int{}},
		{"self-loop", 2, [][]int{{0, 1}, {1, 1}}, []int{}},
		{"cycle unreachable from 0", 4, [][]int{{0, 1}, {2, 3}, {3, 2}}, []int{}},
	}
	for _, tc := range tests {
		got, err := TopologicalSort(tc.n, tc.edges)
		if err != nil || !slices.Equal(got, tc.want) || got == nil {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestOrderRespectsEveryEdgeOfRandomDAGs(t *testing.T) {
	rng := rand.New(rand.NewSource(12))
	for trial := 0; trial < 100; trial++ {
		n := 1 + rng.Intn(12)
		var edges [][]int
		for i := 0; i < 2*n; i++ {
			u, v := rng.Intn(n), rng.Intn(n)
			if u < v { // edges only go "up": a DAG
				edges = append(edges, []int{u, v})
			}
		}
		order, _ := TopologicalSort(n, edges)
		pos := make([]int, n)
		for i, v := range order {
			pos[v] = i
		}
		if len(order) != n {
			t.Fatalf("order %v has %d vertices, want %d", order, len(order), n)
		}
		for _, e := range edges {
			if pos[e[0]] > pos[e[1]] {
				t.Fatalf("edge %v violated by %v", e, order)
			}
		}
	}
}

func TestTopologicalSortValidatesInput(t *testing.T) {
	if _, err := TopologicalSort(2, [][]int{{0, 2}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
}
