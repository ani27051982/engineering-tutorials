// Unit tests for tarjan.go in the tarjan package.
//
// Author: Animesh Kumar Dubey

package tarjan

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/dsa/algorithms/graphutil"
)

func TestTarjan(t *testing.T) {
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
		{"self-loop is a singleton", 2, [][]int{{0, 0}, {0, 1}}, [][]int{{0}, {1}}},
		{"two cycles joined one way", 6, [][]int{{3, 4}, {4, 3}, {0, 1}, {1, 2}, {2, 0}, {2, 3}, {5, 5}},
			[][]int{{0, 1, 2}, {3, 4}, {5}}},
		{"cross edge into a finished SCC", 3, [][]int{{0, 1}, {1, 0}, {2, 0}}, [][]int{{0, 1}, {2}}},
	}
	for _, tc := range tests {
		got, err := Tarjan(tc.n, tc.edges)
		if err != nil || !reflect.DeepEqual(got, tc.want) {
			t.Errorf("%s: got (%v, %v), want %v", tc.name, got, err, tc.want)
		}
	}
}

func TestTarjanValidatesInput(t *testing.T) {
	if _, err := Tarjan(2, [][]int{{3, 0}}); !errors.Is(err, graphutil.ErrVertexOutOfRange) {
		t.Errorf("bad edge: %v", err)
	}
}
