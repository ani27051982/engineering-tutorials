// Unit tests for topological_sort_kahn.go in the topologicalsortkahn package.
//
// Author: Animesh Kumar Dubey

package topologicalsortkahn

import (
	"errors"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestTopologicalSort(t *testing.T) {
	edges := [][]int{{5, 2}, {5, 0}, {4, 0}, {4, 1}, {2, 3}, {3, 1}}
	got, err := TopologicalSort(6, edges)
	if err != nil || !slices.Equal(got, []int{4, 5, 2, 0, 3, 1}) {
		t.Fatalf("TopologicalSort = %v, %v", got, err)
	}
}

func TestTopologicalSortCycleReturnsEmpty(t *testing.T) {
	got, err := TopologicalSort(3, [][]int{{0, 1}, {1, 2}, {2, 0}})
	if err != nil || got == nil || len(got) != 0 {
		t.Fatalf("TopologicalSort = %#v, %v; want empty slice", got, err)
	}
}

// TestTopologicalSortTreatsEdgesAsDirected replaces the old Graph API test
// "topological sort needs a directed graph": with plain inputs there is no
// undirected mode, so [0, 1] is always the one-way edge 0 -> 1 (an
// undirected edge would be a 2-cycle and give an empty result).
func TestTopologicalSortTreatsEdgesAsDirected(t *testing.T) {
	got, err := TopologicalSort(2, [][]int{{1, 0}})
	if err != nil || !slices.Equal(got, []int{1, 0}) {
		t.Fatalf("TopologicalSort = %v, %v", got, err)
	}
}

func TestTopologicalSortIgnoresWeightsAndKeepsIsolatedVertices(t *testing.T) {
	got, _ := TopologicalSort(4, [][]int{{2, 1, 99}})
	if !slices.Equal(got, []int{0, 2, 3, 1}) {
		t.Fatalf("TopologicalSort = %v", got)
	}
	if got, _ := TopologicalSort(0, nil); got == nil || len(got) != 0 {
		t.Fatalf("empty graph = %#v", got)
	}
}

func TestTopologicalSortValidatesInput(t *testing.T) {
	if _, err := TopologicalSort(2, [][]int{{0, 2}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := TopologicalSort(-3, nil); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("bad n: %v", err)
	}
}
