// Unit tests for connected_components.go in the connectedcomponents package.
//
// Author: Animesh Kumar Dubey

package connectedcomponents

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestConnectedComponents(t *testing.T) {
	tests := []struct {
		name  string
		n     int
		edges [][]int
		want  [][]int
	}{
		{"empty graph", 0, nil, [][]int{}},
		{"single vertex", 1, nil, [][]int{{0}}},
		{"isolated vertices", 4, [][]int{{3, 1}}, [][]int{{0}, {1, 3}, {2}}},
		{"two components", 6, [][]int{{5, 3}, {4, 0}, {0, 2}, {1, 5}}, [][]int{{0, 2, 4}, {1, 3, 5}}},
		{"self-loop and parallel edges", 3, [][]int{{1, 1}, {0, 2}, {2, 0}}, [][]int{{0, 2}, {1}}},
		{"direction is ignored", 3, [][]int{{2, 1}, {1, 0}}, [][]int{{0, 1, 2}}},
	}
	for _, tc := range tests {
		got, err := ConnectedComponents(tc.n, tc.edges)
		if err != nil || !reflect.DeepEqual(got, tc.want) {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestComponentsPartitionTheVertices(t *testing.T) {
	got, _ := ConnectedComponents(7, [][]int{{6, 2}, {2, 4}, {5, 1}, {3, 0}})
	count := map[int]int{}
	for _, c := range got {
		for _, v := range c {
			count[v]++
		}
	}
	for v := 0; v < 7; v++ {
		if count[v] != 1 {
			t.Fatalf("vertex %d appears %d times in %v", v, count[v], got)
		}
	}
}

func TestConnectedComponentsValidatesInput(t *testing.T) {
	if _, err := ConnectedComponents(3, [][]int{{0, 3}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad endpoint: %v", err)
	}
	if _, err := ConnectedComponents(-2, nil); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("negative n: %v", err)
	}
}
