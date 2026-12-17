// Unit tests for kosaraju.go in the kosaraju package.
//
// Author: Animesh Kumar Dubey

package kosaraju

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestKosaraju(t *testing.T) {
	tests := []struct {
		name  string
		n     int
		edges [][]int
		want  [][]int
	}{
		{"empty graph", 0, nil, [][]int{}},
		{"isolated vertices", 3, nil, [][]int{{0}, {1}, {2}}},
		{"classic", 8, [][]int{{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 5}, {5, 3}, {6, 5}, {6, 7}, {7, 6}},
			[][]int{{0, 1, 2}, {3, 4, 5}, {6, 7}}},
		{"dag gives singletons", 4, [][]int{{0, 1}, {0, 2}, {1, 3}, {2, 3}}, [][]int{{0}, {1}, {2}, {3}}},
		{"one big cycle", 4, [][]int{{0, 1}, {1, 2}, {2, 3}, {3, 0}}, [][]int{{0, 1, 2, 3}}},
		{"self-loop is a singleton", 2, [][]int{{0, 0}, {0, 1}}, [][]int{{0}, {1}}},
		{"discovered from a high vertex", 5, [][]int{{4, 2}, {2, 4}, {1, 3}, {3, 1}, {0, 4}}, [][]int{{0}, {1, 3}, {2, 4}}},
	}
	for _, tc := range tests {
		got, err := Kosaraju(tc.n, tc.edges)
		if err != nil || !reflect.DeepEqual(got, tc.want) {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestKosarajuValidatesInput(t *testing.T) {
	if _, err := Kosaraju(2, [][]int{{0, 2}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
	if _, err := Kosaraju(-1, nil); !errors.Is(err, graphutil.ErrInvalidSize) {
		t.Errorf("negative n: %v", err)
	}
}
